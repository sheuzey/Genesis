package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps one stream connected and following any number of symbols, because the providers allow one
 * connection each. It reconnects by itself, waiting longer after each failure, and stops only for
 * failures that trying again cannot fix.
 *
 * @param <S> the open stream
 */
public final class KeptConnection<S extends SocketStream> implements AutoCloseable {

    /** How to work one kind of stream. Every method runs on the control thread, so it may block. */
    public interface Link<S> {
        S connect(Session session) throws Exception;

        void subscribe(S stream, String symbol) throws Exception;

        void unsubscribe(S stream, String symbol) throws Exception;

        /** True when the server refused one symbol and the stream still works for the others. */
        default boolean isRefusal(Exception e) {
            return ServiceException.isPermanent(e);
        }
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
    /** Sorted, because they are subscribed in this order. */
    private final Map<String, Wanted> wanted = new ConcurrentSkipListMap<>();
    private volatile int connection;
    private volatile FeedEvent.State overall;

    // Used on the control thread only.
    private S stream;
    private final Map<String, Wanted> subscribed = new HashMap<>();
    /** Symbols that stay refused until someone asks for them again, and since when. */
    private final Map<String, Long> refused = new HashMap<>();
    private int failures;
    /** The next try, or null. There is never more than one, however often the symbols change while the server is away. */
    private ScheduledFuture<?> next;
    /** Stay connected without a symbol. */
    private boolean idle;

    public KeptConnection(String name, Link<S> link, Duration firstRetry) {
        this.link = link;
        this.firstRetry = firstRetry;
        control = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name).factory());
        control.scheduleWithFixedDelay(this::watch, PING_EVERY.toMillis(), PING_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Follows a symbol as well as any others, reporting to the first caller until it is unfollowed. Also retries after a permanent failure. */
    public void follow(String symbol, Consumer<FeedEvent.State> states) {
        wanted.putIfAbsent(symbol, new Wanted(symbol, states));
        long asked = System.nanoTime();
        control.execute(() -> {
            // While this waited for its turn, the symbol may have been tried already.
            refused.computeIfPresent(symbol, (s, since) -> since - asked < 0 ? null : since);
            // Somebody waits for this, so do not count how often it failed before.
            failures = 0;
            sync();
        });
    }

    /** How the connection itself is doing, whatever the symbols. Null before the first attempt. */
    public FeedEvent.State overall() {
        return overall;
    }

    /** Connects now, even with no symbol yet, for when the user logged in or stored keys. */
    public void connect(boolean evenIfConnected) {
        if (control.isShutdown()) {
            return;
        }
        control.execute(() -> {
            idle = true;
            if (stream != null && !evenIfConnected) {
                return;
            }
            disconnect();
            refused.clear();
            failures = 0;
            sync();
        });
    }

    public void unfollow(String symbol) {
        if (wanted.remove(symbol) != null) {
            control.execute(() -> {
                // One symbol less is no reason to connect.
                if (stream != null || wanted.isEmpty() && !idle) {
                    sync();
                }
            });
        }
    }

    @Override
    public void close() {
        wanted.clear();
        control.execute(() -> {
            cancelNext();
            disconnect();
        });
        control.shutdown();
    }

    /** Makes the connection match what is wanted now. */
    private void sync() {
        cancelNext();
        try {
            for (Wanted old : List.copyOf(subscribed.values())) {
                // Also when it was dropped and wanted again meanwhile: the new follower needs a full first answer.
                if (wanted.get(old.symbol) != old) {
                    subscribed.remove(old.symbol);
                    link.unsubscribe(stream, old.symbol);
                }
            }
            if (wanted.isEmpty() && !idle) {
                if (stream == null) {
                    // Nothing is being tried any more.
                    overall = null;
                }
                return;
            }
            if (stream == null) {
                states(FeedEvent.Status.CONNECTING, "");
                stream = link.connect(new Attempt(++connection));
                overall = new FeedEvent.State(FeedEvent.Status.LIVE, "");
            }
            for (Wanted w : wanted.values()) {
                if (!subscribed.containsKey(w.symbol) && !refused.containsKey(w.symbol)) {
                    subscribe(w);
                }
            }
            failures = 0;
        } catch (Exception e) {
            if (ServiceException.isPermanent(e)) {
                disconnect();
                states(FeedEvent.Status.FAILED, reason(e));
            } else {
                retry(reason(e));
            }
        }
    }

    private void subscribe(Wanted w) throws Exception {
        try {
            link.subscribe(stream, w.symbol);
        } catch (Exception e) {
            if (!link.isRefusal(e)) {
                throw e;
            }
            // Only this symbol has a problem, so the others keep their stream.
            boolean permanent = ServiceException.isPermanent(e);
            if (permanent) {
                refused.put(w.symbol, System.nanoTime());
            } else {
                later(firstRetry.toMillis() * 10);
            }
            state(w, permanent ? FeedEvent.Status.FAILED : FeedEvent.Status.RECONNECTING, reason(e));
            return;
        }
        subscribed.put(w.symbol, w);
        state(w, FeedEvent.Status.LIVE, "");
    }

    /** Only messages written by our own code reach the screen. */
    private static String reason(Exception e) {
        return e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not connect";
    }

    private void retry(String reason) {
        disconnect();
        long delay = Math.min(30_000, firstRetry.toMillis() << Math.min(failures++, 5));
        states(FeedEvent.Status.RECONNECTING, reason);
        later(delay);
    }

    private void later(long millis) {
        cancelNext();
        next = control.schedule(this::sync, millis, TimeUnit.MILLISECONDS);
    }

    private void cancelNext() {
        if (next != null) {
            next.cancel(false);
            next = null;
        }
    }

    private void watch() {
        if (stream == null) {
            return;
        }
        if (stream.silence().compareTo(DEAD_AFTER) > 0) {
            retry("no answer from the server");
        } else {
            stream.ping();
        }
    }

    private void disconnect() {
        connection++;
        subscribed.clear();
        if (stream != null) {
            stream.close();
            stream = null;
        }
    }

    private void state(Wanted w, FeedEvent.Status status, String detail) {
        if (wanted.get(w.symbol) == w) {
            w.states.accept(new FeedEvent.State(status, detail));
        }
    }

    private void states(FeedEvent.Status status, String detail) {
        overall = new FeedEvent.State(status, detail);
        wanted.values().forEach(w -> state(w, status, detail));
    }
}
