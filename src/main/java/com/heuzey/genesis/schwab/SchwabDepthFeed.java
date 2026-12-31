package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Schwab depth from both books, plus level one, for any number of symbols. Owns the one stream connection Schwab allows, news included. */
public final class SchwabDepthFeed implements DepthFeed {

    /** Opens a logged-in stream. Runs off the UI thread. */
    @FunctionalInterface
    public interface Connector {
        SchwabStream connect(SchwabStream.Listener listener) throws Exception;
    }

    /** Everyone who follows one symbol, and what is known about it. */
    private final class Route {
        private final String symbol;
        private final List<DepthListener> listeners = new ArrayList<>();
        private final Map<String, DepthListener.Book> books = new HashMap<>();
        private SchwabMessages.TopMerger merger = new SchwabMessages.TopMerger();
        private DepthListener.Top top;
        /** Null while unknown. */
        private Boolean halted;
        private FeedEvent.State state;
        /** The day that {@link #carried} is about. */
        private LocalDate day;
        private Boolean carried;
        /** When to ask again, in nanoseconds, or null if there is no need. */
        private Long askAgain;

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
                listener.onShorting(merger.shorting(symbol, carried));
            }
            if (halted != null) {
                listener.onHalted(halted);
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
                halted = null;
            }
            listeners.forEach(l -> l.onState(newState));
        }

        synchronized void onData(String service, JsonNode content, Arrival at) {
            if (service.equals("LEVELONE_EQUITIES")) {
                top = merger.merge(content, at);
                checkDayBefore(at.wall().atZone(FeedInfo.MARKET).toLocalDate());
                DepthListener.Shorting shorting = merger.shorting(symbol, carried);
                Boolean says = SchwabMessages.halted(content);
                if (says != null) {
                    halted = says;
                }
                listeners.forEach(l -> {
                    if (says != null) {
                        l.onHalted(says);
                    }
                    l.onTop(top);
                    l.onShorting(shorting);
                });
            } else if (service.endsWith("_BOOK")) {
                DepthListener.Book book = SchwabMessages.book(service, content, at);
                books.put(service, book);
                listeners.forEach(l -> l.onBook(book));
            } else if (service.equals(MINUTES)) {
                Bar minute = SchwabMessages.minute(content);
                if (minute != null) {
                    listeners.forEach(l -> l.onMinute(minute));
                }
            }
        }

        /** Asks once a day whether the short sale restriction of the day before still holds. */
        private void checkDayBefore(LocalDate today) {
            if (today.equals(day) && (askAgain == null || System.nanoTime() - askAgain < 0)) {
                return;
            }
            if (!today.equals(day)) {
                day = today;
                carried = null;
            }
            askAgain = null;
            Thread.ofVirtual().start(() -> {
                Boolean answer = null;
                try {
                    answer = SchwabMessages.carriedOver(rest.dailyPrices(symbol), today);
                } catch (Exception e) {
                    // Handled below, like an answer that does not say.
                }
                onDayBefore(today, answer);
            });
        }

        private synchronized void onDayBefore(LocalDate asked, Boolean answer) {
            if (!asked.equals(day)) {
                return;
            }
            // Schwab still checks every short sale, so a missing answer does not stop them all.
            carried = answer != null && answer;
            askAgain = answer == null ? System.nanoTime() + ASK_AGAIN.toNanos() : null;
            if (top != null) {
                DepthListener.Shorting shorting = merger.shorting(symbol, carried);
                listeners.forEach(l -> l.onShorting(shorting));
            }
        }
    }

    private static final Duration ASK_AGAIN = Duration.ofMinutes(1);

    private static final String MINUTES = "CHART_EQUITY";
    /** What a stock needs, with the fields of each. */
    private static final SequencedMap<String, String> SERVICES = new LinkedHashMap<>();

    static {
        SERVICES.put("LEVELONE_EQUITIES", "0,1,2,3,8,11,12,32,34,35,46,47,48,49");
        SERVICES.put("NYSE_BOOK", "0,1,2,3");
        SERVICES.put("NASDAQ_BOOK", "0,1,2,3");
        SERVICES.put(MINUTES, "0,1,2,3,4,5,6,7,8");
    }

    private final Connector connector;
    private final SchwabRest rest;
    private final Consumer<JsonNode> onAccountActivity;
    private final KeptConnection<SchwabStream> connection;
    private final SchwabNews news;
    private final Map<String, Route> routes = new ConcurrentHashMap<>();

    /** @param onAccountActivity gets each message about an order */
    public SchwabDepthFeed(Connector connector, SchwabRest rest, Consumer<JsonNode> onAccountActivity) {
        this(connector, rest, onAccountActivity, Duration.ofSeconds(1));
    }

    SchwabDepthFeed(Connector connector, SchwabRest rest, Consumer<JsonNode> onAccountActivity, Duration firstRetry) {
        this.connector = connector;
        this.rest = rest;
        this.onAccountActivity = onAccountActivity;
        this.connection = new KeptConnection<>("schwab-control", new Link(), firstRetry);
        this.news = new SchwabNews(connection);
    }

    @Override
    public synchronized void subscribe(String symbol, DepthListener listener) {
        Route route = routes.computeIfAbsent(symbol, Route::new);
        route.add(listener);
        connection.follow(symbol, route::onState);
    }

    public NewsFeed news() {
        return news;
    }

    /** How the connection is doing, or null before it was needed. */
    public FeedEvent.State connection() {
        return connection.overall();
    }

    @Override
    public boolean isSilent() {
        return connection.isSilent();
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
            onAccountActivity.accept(content);
            return;
        }
        if (service.equals(SchwabNews.SERVICE)) {
            news.deliver(content, at);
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
            } catch (IOException e) {
                // Orders are also re-read on a timer, so the ladder still works without this.
            }
            return stream;
        }

        @Override
        public void subscribe(SchwabStream stream, String symbol) throws Exception {
            if (SchwabNews.owns(symbol)) {
                SchwabNews.subscribe(stream, symbol);
                return;
            }
            // The ladder matters more than the minutes. Without them the chart still gets its candles from the quotes and the price history.
            stream.subscribeAll(symbol, SERVICES, MINUTES);
        }

        @Override
        public void unsubscribe(SchwabStream stream, String symbol) throws Exception {
            if (SchwabNews.owns(symbol)) {
                SchwabNews.unsubscribe(stream, symbol);
                return;
            }
            stream.unsubscribeAll(symbol, SERVICES.keySet());
        }

        @Override
        public boolean isRefusal(Exception e) {
            return e instanceof SchwabStream.Refused;
        }
    }
}
