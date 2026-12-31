package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Followers;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Alpaca trades for any number of symbols over one connection. Reconnects by itself, and reports each break in the data. */
public final class AlpacaTradeFeed implements TradeFeed {

    private final FeedInfo info;
    private final KeptConnection<AlpacaStream> connection;
    private final Map<String, Followers> routes = new ConcurrentHashMap<>();
    /** Also of stocks that no window shows, because a halt is only told once. */
    private final Map<String, HaltTracker> halts = new ConcurrentHashMap<>();
    /** The price limits that apply now, for the same reason. */
    private final Map<String, FeedEvent> limits = new ConcurrentHashMap<>();

    public AlpacaTradeFeed(FeedInfo info, AlpacaStream.Connector connector) {
        this(info, connector, Duration.ofSeconds(1));
    }

    AlpacaTradeFeed(FeedInfo info, AlpacaStream.Connector connector, Duration firstRetry) {
        this.info = info;
        this.connection = new KeptConnection<>("alpaca-control", new Link(connector), firstRetry);
    }

    @Override
    public FeedInfo info() {
        return info;
    }

    @Override
    public synchronized void subscribe(String symbol, TradeListener listener) {
        Followers route = routes.computeIfAbsent(symbol, s -> new Followers(halt(s), limits.get(s)));
        route.add(listener);
        connection.follow(symbol, route::on);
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
    public synchronized void unsubscribe(TradeListener listener) {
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

    private void deliver(String type, JsonNode message, Arrival at) {
        FeedEvent event = AlpacaMessages.parse(type, message, at);
        if (event != null) {
            deliver(event);
        }
        if (event instanceof FeedEvent.Trade t) {
            HaltTracker tracker = halts.get(t.symbol());
            if (tracker != null && AlpacaMessages.isNew(message) && tracker.traded(t.time())) {
                deliver(halt(t.symbol()));
            }
        } else if (event == null || event instanceof FeedEvent.Limits) {
            String symbol = AlpacaMessages.symbol(message);
            if (event != null) {
                limits.put(symbol, event);
            }
            if (AlpacaMessages.halt(halts.computeIfAbsent(symbol, s -> new HaltTracker()), type, message)) {
                deliver(halt(symbol));
            }
        }
    }

    private void deliver(FeedEvent event) {
        Followers route = routes.get(symbolOf(event));
        if (route != null) {
            route.on(event);
        }
    }

    /** What is known about it, or null. */
    private FeedEvent halt(String symbol) {
        HaltTracker tracker = halts.get(symbol);
        return tracker == null || tracker.halt() == null ? null : new FeedEvent.HaltChange(symbol, tracker.halt());
    }

    private static String symbolOf(FeedEvent event) {
        return switch (event) {
            case FeedEvent.Trade t -> t.symbol();
            case FeedEvent.Quote q -> q.symbol();
            case FeedEvent.Correction c -> c.symbol();
            case FeedEvent.Cancel c -> c.symbol();
            case FeedEvent.HaltChange h -> h.symbol();
            case FeedEvent.Limits l -> l.symbol();
            case FeedEvent.State s -> "";
        };
    }

    private final class Link implements KeptConnection.Link<AlpacaStream> {
        private final AlpacaStream.Connector connector;

        Link(AlpacaStream.Connector connector) {
            this.connector = connector;
        }

        @Override
        public AlpacaStream connect(KeptConnection.Session session) throws Exception {
            // They may have changed without a connection, and only changes are sent.
            limits.clear();
            return connector.connect(new AlpacaStream.Listener() {
                @Override
                public void onData(String type, JsonNode message, Arrival at) {
                    if (session.isCurrent()) {
                        deliver(type, message, at);
                    }
                }

                @Override
                public void onLost(String reason) {
                    session.lost(reason);
                }
            });
        }

        @Override
        public void subscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.subscribe(ShareClass.withDot(symbol));
            stream.followHalts(ShareClass.withDot(symbol));
        }

        @Override
        public void unsubscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.unsubscribe(ShareClass.withDot(symbol));
            stream.unfollowHalts(ShareClass.withDot(symbol));
        }
    }
}
