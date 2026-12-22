package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Alpaca trades for one symbol at a time. Reconnects by itself, and reports each break in the data. */
public final class AlpacaTradeFeed implements TradeFeed {

    /** Opens a logged-in stream. Runs off the UI thread, so it may read the Keychain. */
    @FunctionalInterface
    public interface Connector {
        AlpacaStream connect(AlpacaStream.Listener listener) throws Exception;
    }

    private record Subscription(String symbol, TradeListener listener) {
    }

    private static final Duration PING_EVERY = Duration.ofSeconds(5);
    /** No frame for this long, pongs included, means the connection is dead even if nothing said so. */
    private static final Duration DEAD_AFTER = Duration.ofSeconds(20);

    private final FeedInfo info;
    private final Connector connector;
    private final Duration firstRetry;
    private final ScheduledExecutorService control = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("alpaca-control").factory());
    private volatile Subscription wanted;
    private volatile int connection;

    // Used on the control thread only.
    private AlpacaStream stream;
    private String subscribed;
    private int failures;

    public AlpacaTradeFeed(FeedInfo info, Connector connector) {
        this(info, connector, Duration.ofSeconds(1));
    }

    AlpacaTradeFeed(FeedInfo info, Connector connector, Duration firstRetry) {
        this.info = info;
        this.connector = connector;
        this.firstRetry = firstRetry;
        control.scheduleWithFixedDelay(this::watch, PING_EVERY.toMillis(), PING_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public FeedInfo info() {
        return info;
    }

    @Override
    public void subscribe(String symbol, TradeListener listener) {
        wanted = new Subscription(symbol, listener);
        control.execute(this::sync);
    }

    @Override
    public void unsubscribe(String symbol) {
        Subscription s = wanted;
        if (s != null && s.symbol.equals(symbol)) {
            wanted = null;
            control.execute(this::sync);
        }
    }

    @Override
    public void close() {
        wanted = null;
        control.execute(this::disconnect);
        control.shutdown();
    }

    /** Makes the connection match what is wanted now. */
    private void sync() {
        Subscription want = wanted;
        try {
            if (stream != null && subscribed != null && (want == null || !subscribed.equals(want.symbol))) {
                String old = subscribed;
                subscribed = null;
                stream.unsubscribe(old);
            }
            if (want == null) {
                return;
            }
            if (stream == null) {
                state(want, FeedEvent.Status.CONNECTING, "");
                int id = ++connection;
                stream = connector.connect(new AlpacaStream.Listener() {
                    @Override
                    public void onData(String type, JsonNode message, Arrival at) {
                        deliver(id, AlpacaMessages.parse(type, message, at));
                    }

                    @Override
                    public void onLost(String reason) {
                        if (!control.isShutdown()) {
                            control.execute(() -> {
                                if (id == connection && stream != null) {
                                    retry(reason);
                                }
                            });
                        }
                    }
                });
            }
            if (subscribed == null) {
                stream.subscribe(want.symbol);
                subscribed = want.symbol;
            }
            failures = 0;
            state(want, FeedEvent.Status.LIVE, "");
        } catch (AlpacaStream.Rejected e) {
            if (e.permanent()) {
                disconnect();
                state(want, FeedEvent.Status.FAILED, e.getMessage());
            } else {
                retry(e.getMessage());
            }
        } catch (MissingKeys e) {
            state(want, FeedEvent.Status.FAILED, e.getMessage());
        } catch (Exception e) {
            // Only messages written by our own code reach the screen.
            retry(e instanceof java.io.IOException && e.getMessage() != null ? e.getMessage() : "could not connect");
        }
    }

    private void retry(String reason) {
        disconnect();
        long delay = Math.min(30_000, firstRetry.toMillis() << Math.min(failures++, 5));
        state(wanted, FeedEvent.Status.RECONNECTING, reason);
        control.schedule(() -> {
            if (stream == null) {
                sync();
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void watch() {
        if (stream == null) {
            return;
        }
        if (stream.silence().compareTo(DEAD_AFTER) > 0) {
            retry("no answer from Alpaca");
        } else {
            stream.ping();
        }
    }

    private void disconnect() {
        connection++;
        subscribed = null;
        if (stream != null) {
            stream.close();
            stream = null;
        }
    }

    private void deliver(int from, FeedEvent event) {
        Subscription s = wanted;
        if (event != null && s != null && from == connection && symbolOf(event).equals(s.symbol)) {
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

    private void state(Subscription s, FeedEvent.Status status, String detail) {
        if (s != null && s == wanted) {
            s.listener.on(new FeedEvent.State(status, detail, Instant.now()));
        }
    }

    /** Thrown by a connector when there is nothing to log in with. */
    public static final class MissingKeys extends java.io.IOException {
        public MissingKeys() {
            super("No Alpaca keys stored. Run ./measure keys, then press Return in the symbol box");
        }
    }
}
