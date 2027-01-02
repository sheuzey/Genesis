package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;

import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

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

    /**
     * When silence means trouble. Any frame ends it, pongs included.
     *
     * @param ping    how often to ask for a sign of life
     * @param silent  after this long the user should know
     * @param dead    after this long the connection is given up, even if nothing said that it is gone
     * @param unknown the same for a server that never answered a ping
     * @param steady  a connection that lasted this long is worth another one at once
     */
    record Patience(Duration ping, Duration silent, Duration dead, Duration unknown, Duration steady) {
        static final Patience NORMAL = new Patience(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(20),
                Duration.ofSeconds(30));
    }

    private final Link<S> link;
    private final Duration firstRetry;
    private final Patience patience;
    private final ScheduledExecutorService control;
    /** Sorted, because they are subscribed in this order. */
    private final Map<String, Wanted> wanted = new ConcurrentSkipListMap<>();
    private volatile int connection;
    private volatile FeedEvent.State overall;

    /** Only the control thread changes it. */
    private volatile S stream;

    // Used on the control thread only.
    private long connectedAt;
    private final Map<String, Wanted> subscribed = new HashMap<>();
    /** Symbols that stay refused until someone asks for them again, and since when. */
    private final Map<String, Long> refused = new HashMap<>();
    private int failures;
    /** The next try, or null. There is never more than one, however often the symbols change while the server is away. */
    private ScheduledFuture<?> next;
    /** Stay connected without a symbol. */
    private boolean idle;

    public KeptConnection(String name, Link<S> link, Duration firstRetry) {
        this(name, link, firstRetry, Patience.NORMAL);
    }

    KeptConnection(String name, Link<S> link, Duration firstRetry, Patience patience) {
        this.link = link;
        this.firstRetry = firstRetry;
        this.patience = patience;
        control = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name).factory());
        control.scheduleWithFixedDelay(this::watch, patience.ping.toMillis(), patience.ping.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** True while the server does not answer, but may still come back by itself. Any thread may ask. */
    public boolean isSilent() {
        S now = stream;
        return now != null && now.answersPings() && now.silence().compareTo(patience.silent) > 0;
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

    /** Connects if nobody needed it so far, and stays connected without a symbol. One that keeps failing goes on at its own pace. */
    public void stay() {
        if (!control.isShutdown()) {
            control.execute(() -> {
                idle = true;
                if (overall == null) {
                    sync();
                }
            });
        }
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
        if (stream == null && wanted.isEmpty() && !idle) {
            // Nothing is being tried any more.
            overall = null;
            return;
        }
        try {
            if (stream == null) {
                states(FeedEvent.Status.CONNECTING, "");
                stream = link.connect(new Attempt(++connection));
                connectedAt = System.nanoTime();
                overall = new FeedEvent.State(FeedEvent.Status.LIVE, "");
            }
            // Each step can take as long as an answer, and what is wanted can change meanwhile. New ones always go first,
            // because someone is waiting for them.
            Set<Wanted> tried = new HashSet<>();
            while (true) {
                Wanted missing = first(wanted.values(), w -> !subscribed.containsKey(w.symbol) && !refused.containsKey(w.symbol) && !tried.contains(w));
                // Also when it was dropped and wanted again meanwhile: the new follower needs a full first answer.
                Wanted old = missing != null ? null : first(subscribed.values(), w -> wanted.get(w.symbol) != w);
                if (missing != null) {
                    tried.add(missing);
                    subscribe(missing);
                } else if (old != null) {
                    subscribed.remove(old.symbol);
                    link.unsubscribe(stream, old.symbol);
                } else {
                    break;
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

    private static Wanted first(Collection<Wanted> from, Predicate<Wanted> test) {
        return from.stream().filter(test).findFirst().orElse(null);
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
        // A connection that was fine until now gets another one at once. One that keeps failing has to wait longer each time.
        boolean steady = stream != null && System.nanoTime() - connectedAt > patience.steady.toNanos();
        disconnect();
        long delay = steady ? 0 : Math.min(30_000, firstRetry.toMillis() << Math.min(failures++, 5));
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
        if (stream.silence().compareTo(stream.answersPings() ? patience.dead : patience.unknown) > 0) {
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
