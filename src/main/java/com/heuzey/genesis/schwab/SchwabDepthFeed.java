package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;

/** Schwab depth from both books, plus level one. Owns the one stream connection Schwab allows. */
public final class SchwabDepthFeed implements DepthFeed {

    /** Opens a logged-in stream. Runs off the UI thread. */
    @FunctionalInterface
    public interface Connector {
        SchwabStream connect(SchwabStream.Listener listener) throws Exception;
    }

    private static final class Subscription {
        final String symbol;
        final DepthListener listener;
        final SchwabMessages.TopMerger top = new SchwabMessages.TopMerger();

        Subscription(String symbol, DepthListener listener) {
            this.symbol = symbol;
            this.listener = listener;
        }
    }

    private static final String[] BOOKS = {"NYSE_BOOK", "NASDAQ_BOOK"};

    private final Connector connector;
    private final Runnable onAccountActivity;
    private final KeptConnection<SchwabStream> connection;
    private volatile Subscription wanted;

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
    public void subscribe(String symbol, DepthListener listener) {
        wanted = new Subscription(symbol, listener);
        connection.follow(symbol, listener::onState);
    }

    @Override
    public void unsubscribe(String symbol) {
        Subscription s = wanted;
        if (s != null && s.symbol.equals(symbol)) {
            wanted = null;
        }
        connection.unfollow(symbol);
    }

    @Override
    public void close() {
        wanted = null;
        connection.close();
    }

    private void deliver(String service, JsonNode content, Arrival at) {
        if (service.equals("ACCT_ACTIVITY")) {
            onAccountActivity.run();
            return;
        }
        Subscription s = wanted;
        if (s == null || !content.path("key").asString("").equals(s.symbol)) {
            return;
        }
        if (service.equals("LEVELONE_EQUITIES")) {
            s.listener.onTop(s.top.merge(content, at));
            s.listener.onShorting(s.top.shorting(s.symbol));
        } else if (service.endsWith("_BOOK")) {
            s.listener.onBook(SchwabMessages.book(service, content, at));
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
    }
}
