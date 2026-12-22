package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;

/** Alpaca trades for one symbol at a time. Reconnects by itself, and reports each break in the data. */
public final class AlpacaTradeFeed implements TradeFeed {

    /** Opens a logged-in stream. Runs off the UI thread, so it may read the Keychain. */
    @FunctionalInterface
    public interface Connector {
        AlpacaStream connect(AlpacaStream.Listener listener) throws Exception;
    }

    private record Subscription(String symbol, TradeListener listener) {
    }

    private final FeedInfo info;
    private final KeptConnection<AlpacaStream> connection;
    private volatile Subscription wanted;

    public AlpacaTradeFeed(FeedInfo info, Connector connector) {
        this(info, connector, Duration.ofSeconds(1));
    }

    AlpacaTradeFeed(FeedInfo info, Connector connector, Duration firstRetry) {
        this.info = info;
        this.connection = new KeptConnection<>("alpaca-control", new Link(connector), firstRetry);
    }

    @Override
    public FeedInfo info() {
        return info;
    }

    @Override
    public void subscribe(String symbol, TradeListener listener) {
        wanted = new Subscription(symbol, listener);
        connection.follow(symbol, listener::on);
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

    private void deliver(FeedEvent event) {
        Subscription s = wanted;
        if (event != null && s != null && symbolOf(event).equals(s.symbol)) {
            s.listener.on(event);
        }
    }

    private static String symbolOf(FeedEvent event) {
        return switch (event) {
            case FeedEvent.Trade t -> t.symbol();
            case FeedEvent.Quote q -> q.symbol();
            case FeedEvent.Correction c -> c.symbol();
            case FeedEvent.Cancel c -> c.symbol();
            case FeedEvent.State s -> "";
        };
    }

    private final class Link implements KeptConnection.Link<AlpacaStream> {
        private final Connector connector;

        Link(Connector connector) {
            this.connector = connector;
        }

        @Override
        public AlpacaStream connect(KeptConnection.Session session) throws Exception {
            return connector.connect(new AlpacaStream.Listener() {
                @Override
                public void onData(String type, JsonNode message, Arrival at) {
                    if (session.isCurrent()) {
                        deliver(AlpacaMessages.parse(type, message, at));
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
            stream.subscribe(symbol);
        }

        @Override
        public void unsubscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.unsubscribe(symbol);
        }

        @Override
        public void ping(AlpacaStream stream) {
            stream.ping();
        }

        @Override
        public Duration silence(AlpacaStream stream) {
            return stream.silence();
        }

        @Override
        public void close(AlpacaStream stream) {
            stream.close();
        }

        @Override
        public boolean isPermanent(Exception e) {
            return e instanceof MissingKeys || e instanceof AlpacaStream.Rejected r && r.permanent();
        }
    }

    /** Thrown by a connector when there is nothing to log in with. */
    public static final class MissingKeys extends java.io.IOException {
        public MissingKeys() {
            super("No Alpaca keys stored. Run ./measure keys, then press Return in the symbol box");
        }
    }
}
