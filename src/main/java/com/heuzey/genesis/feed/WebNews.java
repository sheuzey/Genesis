package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.FeedEvent.State;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * News from a web service: what it has so far, older ones on request, and new ones by asking again and again, from a
 * stream, or both. All requests come from one thread, one after the other.
 */
public abstract class WebNews implements NewsFeed, AutoCloseable {

    /** @param since everything from here on has been sent by now. {@link Instant#MIN} if that is all there is, null if this has not changed */
    public record Batch(List<Headline> headlines, Instant since) {
        public static final Batch NOTHING = new Batch(List.of(), null);
    }

    /** The news of one symbol. */
    protected interface Source {
        /** The newest ones at first, and then what has come or changed since. */
        Batch refresh() throws IOException, InterruptedException;

        /** The next older ones. */
        Batch more() throws IOException, InterruptedException;
    }

    @FunctionalInterface
    private interface Request {
        Batch run() throws IOException, InterruptedException;
    }

    /** Everyone who follows the news of one symbol, and what came so far. */
    private final class Route {
        private final String symbol;
        private final Source source;
        private final List<Listener> listeners = new ArrayList<>();
        private final Map<String, Headline> headlines = new LinkedHashMap<>();
        /** How the last request went. */
        private State asked = new State(Status.CONNECTING, "");
        /** Trouble with the stream, or null. */
        private State trouble;
        private State state = asked;
        private Instant since;
        private final AtomicBoolean asking = new AtomicBoolean();
        private ScheduledFuture<?> timer;
        private volatile long notBefore = System.nanoTime();

        Route(String symbol) {
            this.symbol = symbol;
            source = source(symbol);
        }

        synchronized void add(Listener listener) {
            listeners.add(listener);
            listener.onState(state);
            headlines.values().forEach(listener::onHeadline);
            if (since != null) {
                listener.onReach(kinds, since);
            }
        }

        /** Returns true if nobody is left. */
        synchronized boolean remove(Listener listener) {
            listeners.remove(listener);
            return listeners.isEmpty();
        }

        private synchronized void onState(State newAsked, State newTrouble) {
            asked = newAsked;
            trouble = newTrouble;
            State s = trouble == null ? asked : trouble;
            if (state.status() != s.status() || !state.detail().equals(s.detail())) {
                state = s;
                listeners.forEach(l -> l.onState(s));
            }
            last = state;
        }

        synchronized void take(Batch batch) {
            for (Headline h : batch.headlines()) {
                Headline old = headlines.get(h.id());
                // A change to an article can come without its story.
                Headline kept = old == null || !h.story().isEmpty() ? h : h.withStory(old.story());
                if (!kept.equals(old)) {
                    headlines.put(h.id(), kept);
                    listeners.forEach(l -> l.onHeadline(kept));
                }
            }
            if (batch.since() != null) {
                since = batch.since();
                listeners.forEach(l -> l.onReach(kinds, since));
            }
        }

        /** Whenever the stream begins or comes back, some may have come before it. */
        void onStream(State s) {
            boolean live = s.status() == Status.LIVE;
            if (live || every == null && s.status() != Status.CONNECTING && since == null) {
                refresh();
            }
            if (needsStream) {
                // Without a key there is no stream either, and that has been said.
                onState(asked, live || s.status() == Status.FAILED && asked.status() == Status.LIVE && !asked.detail().isEmpty() ? null : s);
            }
        }

        void refresh() {
            read(source::refresh);
        }

        void more() {
            asking.set(false);
            read(source::more);
        }

        private void read(Request request) {
            if (routes.get(symbol) != this || System.nanoTime() - notBefore < 0) {
                return;
            }
            try {
                take(request.run());
                onState(new State(Status.LIVE, ""), trouble);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Duration pause = pause(e);
                boolean permanent = ServiceException.isPermanent(e);
                notBefore = System.nanoTime() + pause.toNanos();
                onState(new State(isUnused(e) ? Status.LIVE : permanent ? Status.FAILED : Status.RECONNECTING,
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), trouble);
                if (every == null && !permanent && !worker.isShutdown()) {
                    worker.schedule(this::refresh, pause.toMillis() + 1, TimeUnit.MILLISECONDS);
                }
            }
        }
    }

    private final Set<Kind> kinds;
    private final Duration every;
    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker;
    private volatile State last;
    private KeptConnection<?> stream;
    private boolean needsStream;

    /**
     * @param kinds what this source brings
     * @param every how often to ask for new ones, or null if only the stream brings them
     */
    protected WebNews(String name, Set<Kind> kinds, Duration every) {
        this.kinds = kinds;
        this.every = every;
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name).factory());
    }

    /**
     * For a service that also sends new articles by itself, before anyone follows a symbol.
     *
     * @param needed whether to tell the user about trouble with it, because new ones do not come without it
     */
    protected final void use(KeptConnection<?> newStream, boolean needed) {
        stream = newStream;
        needsStream = needed;
    }

    /** For each article from the stream. Nothing happens unless someone follows the symbol. */
    protected final void onStreamed(String symbol, Headline headline) {
        Route route = routes.get(symbol);
        if (route != null) {
            route.take(new Batch(List.of(headline), null));
        }
    }

    /** For trouble that the connection does not know about, and for its end. */
    protected final void onStream(State state) {
        routes.values().forEach(route -> worker.execute(() -> route.onStream(state)));
    }

    /** The symbols that someone follows. */
    protected final Set<String> followed() {
        return routes.keySet();
    }

    protected abstract Source source(String symbol);

    /** True if this source is an extra that the user has not set up. Then the reason is only a hint. */
    protected boolean isUnused(Exception e) {
        return false;
    }

    /** How long to leave the service alone after a failure, unless {@link #retry} comes first. */
    protected Duration pause(Exception e) {
        // Looking for a missing key starts a program each time, and the user enters it in the app, which then says so.
        return e instanceof SecretStore.Missing ? Duration.ofDays(1) : Duration.ofSeconds(30);
    }

    /** How the last request went, or null before the first one. */
    public State connection() {
        return last;
    }

    /** Asks at once, with a new key if there is one. */
    public void retry() {
        routes.values().forEach(route -> route.notBefore = System.nanoTime());
        if (stream != null) {
            stream.connect(true);
        }
        if (every != null) {
            routes.values().forEach(route -> worker.execute(route::refresh));
        }
    }

    @Override
    public synchronized void subscribe(String symbol, Listener listener) {
        Route known = routes.get(symbol);
        if (known != null) {
            known.add(listener);
            return;
        }
        Route route = new Route(symbol);
        routes.put(symbol, route);
        route.add(listener);
        if (every != null) {
            route.timer = worker.scheduleWithFixedDelay(route::refresh, 0, every.toMillis(), TimeUnit.MILLISECONDS);
        }
        if (stream != null) {
            stream.follow(symbol, state -> {
                if (!worker.isShutdown()) {
                    worker.execute(() -> route.onStream(state));
                }
            });
        }
    }

    @Override
    public synchronized void unsubscribe(Listener listener) {
        routes.values().removeIf(route -> {
            boolean empty = route.remove(listener);
            if (empty && route.timer != null) {
                route.timer.cancel(false);
            }
            if (empty && stream != null) {
                stream.unfollow(route.symbol);
            }
            return empty;
        });
    }

    @Override
    public void more(String symbol, Set<Kind> wanted) {
        Route route = routes.get(symbol);
        // The list asks again and again while its end is in sight.
        if (route != null && !Collections.disjoint(kinds, wanted) && route.asking.compareAndSet(false, true)) {
            worker.execute(route::more);
        }
    }

    @Override
    public void close() {
        routes.clear();
        if (stream != null) {
            stream.close();
        }
        worker.shutdownNow();
    }
}
