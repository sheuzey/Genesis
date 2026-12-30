package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.PlainText;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.feed.WebNews;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Alpaca's news: the newest articles about a stock, older ones on request, and new ones from a stream as they are
 * published. It also asks every few seconds, because not every account may have the stream, and nothing else would show it.
 */
public final class AlpacaNews extends WebNews {

    /** The most that Alpaca sends at once. */
    private static final int PAGE = 50;
    private static final Duration EVERY = Duration.ofSeconds(10);
    /** Before its first article. Without a start Alpaca only sends today's. */
    private static final String BEGINNING = "2015-01-01";

    /**
     * @param newest when the last one changed, or null if there is none
     * @param oldest the same for the first one
     * @param next   leads to the older ones, or is empty at the end
     */
    public record Page(List<Headline> headlines, Instant newest, Instant oldest, String next) {
    }

    private final class Articles implements Source {
        private final String symbol;
        private Instant newest;
        private String next = "";

        Articles(String symbol) {
            this.symbol = symbol;
        }

        @Override
        public Batch refresh() throws IOException, InterruptedException {
            if (newest == null) {
                Page page = page(symbol, BEGINNING, "");
                newest = page.newest();
                next = page.next();
                return new Batch(page.headlines(), since(page));
            }
            List<Headline> changed = new ArrayList<>();
            String start = newest.toString();
            String token = "";
            // After a night's sleep there can be more than one page.
            do {
                Page page = page(symbol, start, token);
                changed.addAll(page.headlines());
                if (page.newest() != null && page.newest().isAfter(newest)) {
                    newest = page.newest();
                }
                token = page.next();
            } while (!token.isEmpty());
            return new Batch(changed, null);
        }

        @Override
        public Batch more() throws IOException, InterruptedException {
            if (next.isEmpty()) {
                return Batch.NOTHING;
            }
            Page page = page(symbol, BEGINNING, next);
            next = page.next();
            return new Batch(page.headlines(), since(page));
        }

        /** The pages go by the last change, so every article that was written since then is there. */
        private static Instant since(Page page) {
            return page.next().isEmpty() ? Instant.MIN : page.oldest();
        }
    }

    /**
     * Keeps the stream. It only connects while the trades are connected: if Alpaca counted both as one, the news would
     * otherwise take the place of the tape.
     */
    private final class Link implements KeptConnection.Link<AlpacaStream> {
        private final AlpacaStream.Connector connector;
        private final BooleanSupplier tradesAreLive;

        Link(AlpacaStream.Connector connector, BooleanSupplier tradesAreLive) {
            this.connector = connector;
            this.tradesAreLive = tradesAreLive;
        }

        @Override
        public AlpacaStream connect(KeptConnection.Session session) throws Exception {
            if (!tradesAreLive.getAsBoolean()) {
                throw new IOException("waiting for the trades");
            }
            return connector.connect(new AlpacaStream.Listener() {
                @Override
                public void onData(String type, JsonNode message, Arrival at) {
                    if (session.isCurrent() && type.equals("n")) {
                        deliver(message);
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
        }

        @Override
        public void unsubscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.unsubscribe(ShareClass.withDot(symbol));
        }
    }

    private final AlpacaRest rest;

    /** Without the stream. */
    public AlpacaNews(AlpacaRest rest) {
        this(rest, EVERY);
    }

    AlpacaNews(AlpacaRest rest, Duration every) {
        super("alpaca-news", Set.of(Headline.Kind.ARTICLE), every);
        this.rest = rest;
    }

    /** @param stream opens the news stream. Runs off the UI thread */
    public AlpacaNews(AlpacaRest rest, AlpacaStream.Connector stream, BooleanSupplier tradesAreLive) {
        this(rest, EVERY, stream, tradesAreLive, Duration.ofSeconds(1));
    }

    AlpacaNews(AlpacaRest rest, Duration every, AlpacaStream.Connector stream, BooleanSupplier tradesAreLive, Duration firstRetry) {
        this(rest, every);
        use(new KeptConnection<>("alpaca-news-control", new Link(stream, tradesAreLive), firstRetry), false);
    }

    private void deliver(JsonNode message) {
        Headline h = headline(message);
        if (h != null) {
            followed().stream().filter(s -> h.symbols().contains(ShareClass.withDot(s))).forEach(s -> onStreamed(s, h));
        }
    }

    @Override
    protected Source source(String symbol) {
        return new Articles(symbol);
    }

    @Override
    public void retry() {
        rest.forget();
        super.retry();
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
        Instant oldest = null;
        for (JsonNode n : answer.path("news")) {
            Headline h = headline(n);
            if (h != null) {
                headlines.add(h);
                Instant changed = Objects.requireNonNullElse(Json.time(n, "updated_at"), h.time());
                newest = newest == null || changed.isAfter(newest) ? changed : newest;
                oldest = oldest == null || changed.isBefore(oldest) ? changed : oldest;
            }
        }
        return new Page(headlines, newest, oldest, answer.path("next_page_token").asString(""));
    }

    /** Null without a headline or a time. */
    static Headline headline(JsonNode n) {
        String title = PlainText.line(n.path("headline").asString(""));
        Instant time = Json.time(n, "created_at");
        if (title.isEmpty() || time == null) {
            return null;
        }
        String story = PlainText.of(n.path("content").asString(""));
        String summary = PlainText.of(n.path("summary").asString(""));
        String source = n.path("source").asString("").strip();
        // Schwab numbers its headlines too.
        return new Headline("alpaca-" + n.path("id").asString(title), time, title, source.equals("benzinga") ? "Benzinga" : source,
                !story.isEmpty() ? story : summary.equals(title) ? "" : summary, Json.texts(n.path("symbols")), Headline.link(n.path("url").asString("")));
    }
}
