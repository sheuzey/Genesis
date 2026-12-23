package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Schwab depth from both books, plus level one, for any number of symbols. Owns the one stream connection Schwab allows. */
public final class SchwabDepthFeed implements DepthFeed {

    /** Opens a logged-in stream. Runs off the UI thread. */
    @FunctionalInterface
    public interface Connector {
        SchwabStream connect(SchwabStream.Listener listener) throws Exception;
    }

    /** Everyone who follows one symbol, and what is known about it. */
    private static final class Route {
        private final String symbol;
        private final List<DepthListener> listeners = new ArrayList<>();
        private final Map<String, DepthListener.Book> books = new HashMap<>();
        private SchwabMessages.TopMerger merger = new SchwabMessages.TopMerger();
        private DepthListener.Top top;
        private FeedEvent.State state;

        Route(String symbol) {
            this.symbol = symbol;
        }

        /** Schwab sends a full quote only once per connection, so a later listener gets it from here. */
        synchronized void add(DepthListener listener) {
            listeners.add(listener);
            if (state != null) {
                listener.onState(state);
            }
            books.values().forEach(listener::onBook);
            if (top != null) {
                listener.onTop(top);
                listener.onShorting(merger.shorting(symbol));
            }
        }

        /** Returns true if nobody is left. */
        synchronized boolean remove(DepthListener listener) {
            listeners.remove(listener);
            return listeners.isEmpty();
        }

        synchronized void onState(FeedEvent.State newState) {
            state = newState;
            if (state.status() != FeedEvent.Status.LIVE) {
                books.clear();
                merger = new SchwabMessages.TopMerger();
                top = null;
            }
            listeners.forEach(l -> l.onState(newState));
        }

        synchronized void onData(String service, JsonNode content, Arrival at) {
            if (service.equals("LEVELONE_EQUITIES")) {
                top = merger.merge(content, at);
                DepthListener.Shorting shorting = merger.shorting(symbol);
                listeners.forEach(l -> {
                    l.onTop(top);
                    l.onShorting(shorting);
                });
            } else if (service.endsWith("_BOOK")) {
                DepthListener.Book book = SchwabMessages.book(service, content, at);
                books.put(service, book);
                listeners.forEach(l -> l.onBook(book));
            }
        }
    }

    private static final String[] BOOKS = {"NYSE_BOOK", "NASDAQ_BOOK"};

    private final Connector connector;
    private final Runnable onAccountActivity;
    private final KeptConnection<SchwabStream> connection;
    private final Map<String, Route> routes = new ConcurrentHashMap<>();

    /** @param onAccountActivity called when Schwab reports any change to an order */
    public SchwabDepthFeed(Connector connector, Runnable onAccountActivity) {
        this(connector, onAccountActivity, Duration.ofSeconds(1));
    }

    SchwabDepthFeed(Connector connector, Runnable onAccountActivity, Duration firstRetry) {
        this.connector = connector;
        this.onAccountActivity = onAccountActivity;
        this.connection = new KeptConnection<>("schwab-control", new Link(), firstRetry);
    }

    @Override
    public synchronized void subscribe(String symbol, DepthListener listener) {
        Route route = routes.computeIfAbsent(symbol, Route::new);
        route.add(listener);
        connection.follow(symbol, route::onState);
    }

    /** How the connection is doing, or null before it was needed. */
    public FeedEvent.State connection() {
        return connection.overall();
    }

    public void connect(boolean evenIfConnected) {
        connection.connect(evenIfConnected);
    }

    @Override
    public synchronized void unsubscribe(DepthListener listener) {
        routes.forEach((symbol, route) -> {
            if (route.remove(listener)) {
                routes.remove(symbol);
                connection.unfollow(symbol);
            }
        });
    }

    @Override
    public void close() {
        routes.clear();
        connection.close();
    }

    private void deliver(String service, JsonNode content, Arrival at) {
        if (service.equals("ACCT_ACTIVITY")) {
            onAccountActivity.run();
            return;
        }
        Route route = routes.get(content.path("key").asString(""));
        if (route != null) {
            route.onData(service, content, at);
        }
    }

    private final class Link implements KeptConnection.Link<SchwabStream> {

        @Override
        public SchwabStream connect(KeptConnection.Session session) throws Exception {
            SchwabStream stream = connector.connect(new SchwabStream.Listener() {
                @Override
                public void onData(String service, JsonNode content, Arrival at) {
                    if (session.isCurrent()) {
                        deliver(service, content, at);
                    }
                }

                @Override
                public void onLost(String reason) {
                    session.lost(reason);
                }
            });
            try {
                stream.subscribeAccountActivity();
            } catch (java.io.IOException e) {
                // Orders are also re-read on a timer, so the ladder still works without this.
            }
            return stream;
        }

        @Override
        public void subscribe(SchwabStream stream, String symbol) throws Exception {
            stream.subscribe("LEVELONE_EQUITIES", symbol, "0,1,2,3,8,11,12,46,47,48,49");
            for (String book : BOOKS) {
                stream.subscribe(book, symbol, "0,1,2,3");
            }
        }

        @Override
        public void unsubscribe(SchwabStream stream, String symbol) throws Exception {
            stream.unsubscribe("LEVELONE_EQUITIES", symbol);
            for (String book : BOOKS) {
                stream.unsubscribe(book, symbol);
            }
        }

        @Override
        public void ping(SchwabStream stream) {
            stream.ping();
        }

        @Override
        public Duration silence(SchwabStream stream) {
            return stream.silence();
        }

        @Override
        public void close(SchwabStream stream) {
            stream.close();
        }

        @Override
        public boolean isPermanent(Exception e) {
            return e instanceof SchwabAuth.LoginRequired;
        }

        @Override
        public boolean isRefusal(Exception e) {
            return e instanceof SchwabStream.Refused;
        }
    }
}
