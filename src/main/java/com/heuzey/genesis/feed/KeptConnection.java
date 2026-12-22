package com.heuzey.genesis.feed;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps one stream connected and following one symbol. It reconnects by itself, waiting longer after
 * each failure, and stops only for failures that trying again cannot fix.
 *
 * @param <S> the open stream
 */
public final class KeptConnection<S> implements AutoCloseable {

    /** How to work one kind of stream. Every method runs on the control thread, so it may block. */
    public interface Link<S> {
        S connect(Session session) throws Exception;

        void subscribe(S stream, String symbol) throws Exception;

        void unsubscribe(S stream, String symbol) throws Exception;

        void ping(S stream);

        Duration silence(S stream);

        void close(S stream);

        /** True when only the user can fix this, such as a wrong key. */
        boolean isPermanent(Exception e);
    }

    /** One connection attempt, as seen by its stream. */
    public interface Session {
        /** False once this connection has been replaced. Its data must then be ignored. */
        boolean isCurrent();

        void lost(String reason);
    }

    private final class Attempt implements Session {
        private final int id;

        Attempt(int id) {
            this.id = id;
        }

        @Override
        public boolean isCurrent() {
            return id == connection;
        }

        @Override
        public void lost(String reason) {
            if (!control.isShutdown()) {
                control.execute(() -> {
                    if (isCurrent() && stream != null) {
                        retry(reason);
                    }
                });
            }
        }
    }

    private record Wanted(String symbol, Consumer<FeedEvent.State> states) {
    }

    private static final Duration PING_EVERY = Duration.ofSeconds(5);
    /** No frame for this long, pongs included, means the connection is dead even if nothing said so. */
    private static final Duration DEAD_AFTER = Duration.ofSeconds(20);

    private final Link<S> link;
    private final Duration firstRetry;
    private final ScheduledExecutorService control;
    private volatile Wanted wanted;
    private volatile int connection;

    // Used on the control thread only.
    private S stream;
    private String subscribed;
    private int failures;

    public KeptConnection(String name, Link<S> link, Duration firstRetry) {
        this.link = link;
        this.firstRetry = firstRetry;
        control = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name).factory());
        control.scheduleWithFixedDelay(this::watch, PING_EVERY.toMillis(), PING_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Follows a symbol, replacing any earlier one. Also retries after a permanent failure. */
    public void follow(String symbol, Consumer<FeedEvent.State> states) {
        wanted = new Wanted(symbol, states);
        control.execute(this::sync);
    }

    public void unfollow(String symbol) {
        Wanted w = wanted;
        if (w != null && w.symbol.equals(symbol)) {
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
        Wanted want = wanted;
        try {
            if (stream != null && subscribed != null && (want == null || !subscribed.equals(want.symbol))) {
                String old = subscribed;
                subscribed = null;
                link.unsubscribe(stream, old);
            }
            if (want == null) {
                return;
            }
            if (stream == null) {
                state(want, FeedEvent.Status.CONNECTING, "");
                stream = link.connect(new Attempt(++connection));
            }
            if (subscribed == null) {
                link.subscribe(stream, want.symbol);
                subscribed = want.symbol;
            }
            failures = 0;
            state(want, FeedEvent.Status.LIVE, "");
        } catch (Exception e) {
            // Only messages written by our own code reach the screen.
            String reason = e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not connect";
            if (link.isPermanent(e)) {
                disconnect();
                state(want, FeedEvent.Status.FAILED, reason);
            } else {
                retry(reason);
            }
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
        if (link.silence(stream).compareTo(DEAD_AFTER) > 0) {
            retry("no answer from the server");
        } else {
            link.ping(stream);
        }
    }

    private void disconnect() {
        connection++;
        subscribed = null;
        if (stream != null) {
            link.close(stream);
            stream = null;
        }
    }

    private void state(Wanted w, FeedEvent.Status status, String detail) {
        if (w != null && w == wanted) {
            w.states.accept(new FeedEvent.State(status, detail, Instant.now()));
        }
    }
}
