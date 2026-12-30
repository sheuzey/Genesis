package com.heuzey.genesis.databento;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Followers;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Trades, the quotes of the market and of each exchange, and halts of all US exchanges, from Databento. Each symbol has a
 * connection of its own (see {@link DatabentoStream}), which reconnects by itself.
 */
public final class DatabentoFeed implements TradeFeed {

    /** The worst first, for one answer about all connections. */
    private static final List<FeedEvent.Status> WORST = List.of(FeedEvent.Status.FAILED, FeedEvent.Status.RECONNECTING, FeedEvent.Status.CONNECTING,
            FeedEvent.Status.LIVE);

    private final DatabentoStream.Connector connector;
    private final Duration firstRetry;
    private final Map<String, Followed> symbols = new ConcurrentHashMap<>();
    /** What was wrong when the key was tried with no symbol loaded, or null. */
    private volatile FeedEvent.State tried;

    public DatabentoFeed(SecretStore secrets) {
        this(secrets, DatabentoStream.ADDRESS, Duration.ofSeconds(1));
    }

    DatabentoFeed(SecretStore secrets, InetSocketAddress address, Duration firstRetry) {
        connector = listener -> DatabentoStream.connect(address, secrets, listener);
        this.firstRetry = firstRetry;
    }

    @Override
    public FeedInfo info() {
        return FeedInfo.SIP;
    }

    @Override
    public synchronized void subscribe(String symbol, TradeListener listener) {
        Followed followed = symbols.get(symbol);
        boolean isNew = followed == null;
        if (isNew) {
            followed = new Followed(symbol);
            symbols.put(symbol, followed);
        }
        followed.followers.add(listener);
        if (isNew) {
            tried = null;
            followed.connection.follow(symbol, followed.followers::on);
        }
    }

    @Override
    public synchronized void unsubscribe(TradeListener listener) {
        symbols.values().removeIf(f -> {
            boolean nobody = f.followers.remove(listener);
            if (nobody) {
                f.connection.close();
            }
            return nobody;
        });
    }

    /** How the connections are doing: the worst of them, or null before any was needed. */
    public FeedEvent.State connection() {
        return symbols.values().stream().map(f -> f.connection.overall()).filter(Objects::nonNull)
                .min(Comparator.comparingInt(s -> WORST.indexOf(s.status()))).orElse(tried);
    }

    /** Connects again after a new key. Without a symbol it only finds out whether the key is right. */
    public void connect() {
        if (!symbols.isEmpty()) {
            symbols.values().forEach(f -> f.connection.connect(true));
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                connector.connect(new DatabentoStream.Listener() {
                    @Override
                    public void onRecord(DbnRecord record, Arrival at) {
                    }

                    @Override
                    public void onLost(String reason) {
                    }
                }).close();
                tried = null;
            } catch (Exception e) {
                String why = e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not connect";
                tried = new FeedEvent.State(ServiceException.isPermanent(e) ? FeedEvent.Status.FAILED : FeedEvent.Status.RECONNECTING, why);
            }
        });
    }

    @Override
    public synchronized void close() {
        symbols.values().forEach(f -> f.connection.close());
        symbols.clear();
    }

    /** One symbol with its connection. */
    private final class Followed implements KeptConnection.Link<DatabentoStream> {
        private final String symbol;
        private final Followers followers = new Followers(null, null);
        private final KeptConnection<DatabentoStream> connection;

        Followed(String symbol) {
            this.symbol = symbol;
            connection = new KeptConnection<>("databento-control", this, firstRetry);
        }

        @Override
        public DatabentoStream connect(KeptConnection.Session session) throws Exception {
            // The halts of the day come again with each connection, so they are counted from the start.
            Decoder decoder = new Decoder(symbol, new HaltTracker(), followers::on, Instant.now());
            return connector.connect(new DatabentoStream.Listener() {
                @Override
                public void onRecord(DbnRecord record, Arrival at) {
                    if (session.isCurrent()) {
                        decoder.on(record, at);
                    }
                }

                @Override
                public void onLost(String reason) {
                    session.lost(reason);
                }
            });
        }

        @Override
        public void subscribe(DatabentoStream stream, String wanted) throws Exception {
            stream.follow(DatabentoRest.plain(wanted), Instant.now());
        }

        /** There is only this one symbol, and Databento hangs up after an error. So a refusal ends the connection. */
        @Override
        public boolean isRefusal(Exception e) {
            return false;
        }

        @Override
        public void unsubscribe(DatabentoStream stream, String unwanted) {
            // The connection ends with it.
        }
    }
}
