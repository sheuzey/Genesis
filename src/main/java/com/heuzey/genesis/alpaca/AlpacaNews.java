package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent.State;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.feed.PlainText;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Alpaca's news archive: the newest articles about a stock, older ones on request, and new ones as they appear. It asks
 * every few seconds instead of opening a second stream, because Alpaca allows most accounts only one.
 */
public final class AlpacaNews implements NewsFeed, AutoCloseable {

    /** The most that Alpaca sends at once. */
    private static final int PAGE = 50;
    private static final Duration EVERY = Duration.ofSeconds(10);
    private static final Duration AFTER_A_FAILURE = Duration.ofSeconds(30);
    /** Before its first article. Without a start Alpaca only sends today's. */
    private static final String BEGINNING = "2015-01-01";

    /** @param next leads to the older ones, or is empty at the end */
    public record Page(List<Headline> headlines, Instant newest, String next) {
    }

    /** Everyone who follows the news of one symbol, and what came so far. */
    private final class Route {
        private final String symbol;
        private final List<Listener> listeners = new ArrayList<>();
        private final Map<String, Headline> headlines = new LinkedHashMap<>();
        private State state = new State(Status.CONNECTING, "", Instant.now());
        private final AtomicBoolean asking = new AtomicBoolean();
        private ScheduledFuture<?> timer;
        // For the worker thread only.
        private Instant newest;
        private String next = "";
        private long notBefore = System.nanoTime();

        Route(String symbol) {
            this.symbol = symbol;
        }

        synchronized void add(Listener listener) {
            listeners.add(listener);
            listener.onState(state);
            headlines.values().forEach(listener::onHeadline);
        }

        /** Returns true if nobody is left. */
        synchronized boolean remove(Listener listener) {
            listeners.remove(listener);
            return listeners.isEmpty();
        }

        private synchronized void onState(Status status, String detail) {
            if (state.status() != status || !state.detail().equals(detail)) {
                state = new State(status, detail, Instant.now());
                listeners.forEach(l -> l.onState(state));
            }
        }

        private synchronized void onHeadline(Headline h) {
            if (!h.equals(headlines.put(h.id(), h))) {
                listeners.forEach(l -> l.onHeadline(h));
            }
        }

        /** The newest ones at first, and then what has come or changed since. */
        void refresh() {
            read(() -> {
                boolean first = newest == null;
                String start = first ? BEGINNING : newest.toString();
                Page page = page(symbol, start, "");
                take(page);
                if (first) {
                    next = page.next();
                }
                // After a night's sleep there can be more than one page.
                while (!first && !page.next().isEmpty()) {
                    page = page(symbol, start, page.next());
                    take(page);
                }
            });
        }

        void more() {
            asking.set(false);
            read(() -> {
                if (!next.isEmpty()) {
                    Page page = page(symbol, BEGINNING, next);
                    take(page);
                    next = page.next();
                }
            });
        }

        private void take(Page page) {
            page.headlines().forEach(this::onHeadline);
            if (page.newest() != null && (newest == null || page.newest().isAfter(newest))) {
                newest = page.newest();
            }
        }

        private void read(Request request) {
            if (routes.get(symbol) != this || System.nanoTime() < notBefore) {
                return;
            }
            try {
                request.run();
                onState(Status.LIVE, "");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                notBefore = System.nanoTime() + AFTER_A_FAILURE.toNanos();
                boolean permanent = e instanceof SecretStore.Missing || e instanceof AlpacaRest.Refused r && r.permanent();
                onState(permanent ? Status.FAILED : Status.RECONNECTING, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }
    }

    @FunctionalInterface
    private interface Request {
        void run() throws Exception;
    }

    private final AlpacaRest rest;
    private final Duration every;
    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("alpaca-news").factory());

    public AlpacaNews(AlpacaRest rest) {
        this(rest, EVERY);
    }

    AlpacaNews(AlpacaRest rest, Duration every) {
        this.rest = rest;
        this.every = every;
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
        route.timer = worker.scheduleWithFixedDelay(route::refresh, 0, every.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void unsubscribe(Listener listener) {
        routes.values().removeIf(route -> {
            boolean empty = route.remove(listener);
            if (empty) {
                route.timer.cancel(false);
            }
            return empty;
        });
    }

    @Override
    public void more(String symbol) {
        Route route = routes.get(symbol);
        // The list asks again and again while its end is in sight.
        if (route != null && route.asking.compareAndSet(false, true)) {
            worker.execute(route::more);
        }
    }

    @Override
    public void close() {
        routes.clear();
        worker.shutdownNow();
    }

    /** Up to 50 articles, the last changed first. */
    public Page newest(String symbol) throws IOException, InterruptedException {
        return page(symbol, BEGINNING, "");
    }

    private Page page(String symbol, String start, String token) throws IOException, InterruptedException {
        JsonNode answer = rest.get("/v1beta1/news?symbols=" + AlpacaRest.symbol(symbol) + "&start=" + start + "&sort=desc&limit=" + PAGE
                + "&include_content=true" + (token.isEmpty() ? "" : "&page_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8)), "news");
        List<Headline> headlines = new ArrayList<>();
        Instant newest = null;
        for (JsonNode n : answer.path("news")) {
            Headline h = headline(n);
            if (h != null) {
                headlines.add(h);
                Instant changed = time(n, "updated_at", h.time());
                newest = newest == null || changed.isAfter(newest) ? changed : newest;
            }
        }
        return new Page(headlines, newest, answer.path("next_page_token").asString(""));
    }

    /** Null without a headline or a time. */
    static Headline headline(JsonNode n) {
        String title = PlainText.of(n.path("headline").asString("")).replace('\n', ' ');
        Instant time = time(n, "created_at", null);
        if (title.isEmpty() || time == null) {
            return null;
        }
        String story = PlainText.of(n.path("content").asString(""));
        String summary = PlainText.of(n.path("summary").asString(""));
        String source = n.path("source").asString("").strip();
        List<String> symbols = new ArrayList<>();
        n.path("symbols").forEach(s -> symbols.add(s.asString("")));
        // Schwab numbers its headlines too.
        return new Headline("alpaca-" + n.path("id").asString(title), time, title, source.equals("benzinga") ? "Benzinga" : source,
                !story.isEmpty() ? story : summary.equals(title) ? "" : summary, List.copyOf(symbols), link(n.path("url").asString("")));
    }

    private static Instant time(JsonNode n, String field, Instant otherwise) {
        try {
            return Instant.parse(n.path(field).asString(""));
        } catch (DateTimeParseException e) {
            return otherwise;
        }
    }

    /** Null for anything but a web page. */
    private static URI link(String address) {
        try {
            return address.matches("https?://.+") ? URI.create(address) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
