package com.heuzey.genesis.marketnews;

import com.heuzey.genesis.feed.FeedEvent.State;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.PlainText;
import com.heuzey.genesis.feed.WebNews;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Press releases from the wire services, and articles from many publishers, since 2000. MarketNewsAPI sends new ones over a
 * stream. The archive is only asked when a symbol is loaded, when the user scrolls down, and after the stream was gone.
 */
public final class MarketNews extends WebNews {

    /** The most that it sends at once. */
    private static final int PAGE = 100;
    /** An article can arrive after others that were published later. */
    private static final Duration OVERLAP = Duration.ofHours(1);
    /** The same letters can be another company there. */
    private static final Set<String> ABROAD = Set.of("TSX", "TSXV", "CSE", "CNSX", "NEO", "LSE", "AIM", "ASX", "NZX", "JSE", "NSE", "BSE", "HKEX", "SGX", "TSE",
            "XETRA", "FRA", "EURONEXT", "EPA", "AMS", "BIT", "BME", "SIX", "OMX", "STO", "OSL", "CPH", "HEL", "WSE", "TASE", "KRX", "B3");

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
                return page("&sort=published_desc");
            }
            List<Headline> missed = new ArrayList<>();
            String start = "&sort=published_asc&from=" + newest.minus(OVERLAP).truncatedTo(ChronoUnit.SECONDS);
            String cursor = "";
            do {
                JsonNode answer = ask(start + cursor);
                missed.addAll(read(answer, symbol));
                cursor = cursor(answer);
            } while (!cursor.isEmpty());
            return new Batch(missed, null);
        }

        @Override
        public Batch more() throws IOException, InterruptedException {
            return next.isEmpty() ? Batch.NOTHING : page("&sort=published_desc" + next);
        }

        private Batch page(String how) throws IOException, InterruptedException {
            JsonNode answer = ask(how);
            next = cursor(answer);
            Instant oldest = null;
            for (JsonNode n : answer.path("data")) {
                oldest = time(n) == null ? oldest : time(n);
            }
            return new Batch(read(answer, symbol), next.isEmpty() || oldest == null ? Instant.MIN : oldest);
        }

        private JsonNode ask(String how) throws IOException, InterruptedException {
            JsonNode answer = rest.news("tickers=" + encoded(plain(symbol)) + "&type=news,press_release&limit=" + PAGE + how);
            for (JsonNode n : answer.path("data")) {
                Instant t = time(n);
                newest = newest == null || t != null && t.isAfter(newest) ? t : newest;
            }
            return answer;
        }

        private static String cursor(JsonNode answer) {
            String cursor = answer.path("meta").path("next_cursor").asString("");
            return cursor.isEmpty() ? "" : "&cursor=" + encoded(cursor);
        }

        private static String encoded(String text) {
            return URLEncoder.encode(text, StandardCharsets.UTF_8);
        }
    }

    private final class Link implements KeptConnection.Link<MarketNewsStream> {
        private final HttpClient http;
        private final URI address;

        Link(HttpClient http, URI address) {
            this.http = http;
            this.address = address;
        }

        @Override
        public MarketNewsStream connect(KeptConnection.Session session) throws Exception {
            return MarketNewsStream.connect(http, address, rest, new MarketNewsStream.Listener() {
                private boolean limited;

                @Override
                public void onArticle(JsonNode article, Arrival at) {
                    if (session.isCurrent()) {
                        if (limited) {
                            limited = false;
                            onStream(new State(Status.LIVE, "", Instant.now()));
                        }
                        followed().forEach(symbol -> {
                            Headline h = headline(article, symbol);
                            if (h != null) {
                                onStreamed(symbol, h);
                            }
                        });
                    }
                }

                @Override
                public void onDailyLimit() {
                    limited = true;
                    onStream(new State(Status.FAILED, "MarketNewsAPI's live news for today is used up. It goes on at midnight UTC", Instant.now()));
                }

                @Override
                public void onLost(String reason) {
                    session.lost(reason);
                }
            });
        }

        @Override
        public void subscribe(MarketNewsStream stream, String symbol) throws Exception {
            stream.subscribe(MarketNewsStream.channel(symbol));
        }

        @Override
        public void unsubscribe(MarketNewsStream stream, String symbol) throws Exception {
            stream.unsubscribe(MarketNewsStream.channel(symbol));
        }

        @Override
        public boolean isPermanent(Exception e) {
            return e instanceof SecretStore.Missing || isRefusal(e);
        }

        @Override
        public boolean isRefusal(Exception e) {
            return e instanceof MarketNewsStream.Rejected r && r.permanent();
        }
    }

    private final MarketNewsRest rest;

    public MarketNews(HttpClient http, URI stream, MarketNewsRest rest) {
        this(http, stream, rest, Duration.ofSeconds(1));
    }

    MarketNews(HttpClient http, URI stream, MarketNewsRest rest, Duration firstRetry) {
        super("marketnews", Set.of(Kind.ARTICLE, Kind.RELEASE), null);
        this.rest = rest;
        use(new KeptConnection<>("marketnews-control", new Link(http, stream), firstRetry), true);
    }

    @Override
    public void retry() {
        rest.forget();
        super.retry();
    }

    /** One page. */
    public List<Headline> newest(String symbol) throws IOException, InterruptedException {
        return source(symbol).refresh().headlines();
    }

    @Override
    protected Source source(String symbol) {
        return new Articles(symbol);
    }

    @Override
    protected boolean isPermanent(Exception e) {
        return e instanceof MarketNewsRest.Refused r && r.permanent();
    }

    @Override
    protected boolean isUnused(Exception e) {
        return e instanceof SecretStore.Missing;
    }

    /** Schwab writes BRK/B where MarketNewsAPI writes BRK.B. */
    static String plain(String symbol) {
        return symbol.replace('/', '.');
    }

    private static List<Headline> read(JsonNode answer, String symbol) {
        List<Headline> headlines = new ArrayList<>();
        for (JsonNode n : answer.path("data")) {
            Headline h = headline(n, symbol);
            if (h != null) {
                headlines.add(h);
            }
        }
        return headlines;
    }

    /** Null if it is not about this US stock. */
    static Headline headline(JsonNode n, String symbol) {
        Headline h = headline(n);
        String own = plain(symbol);
        List<String> exchanges = n.path("listings").valueStream().filter(l -> l.path("symbol").asString("").equals(own)).map(l -> l.path("exchange").asString("")).toList();
        return h == null || !h.symbols().contains(own) || !exchanges.isEmpty() && ABROAD.containsAll(exchanges) ? null : h;
    }

    /** Null for a notice of a law firm that looks for plaintiffs. */
    public static Headline headline(JsonNode n) {
        String title = PlainText.of(n.path("title").asString("")).replace('\n', ' ');
        Instant time = time(n);
        String type = n.path("type").asString("");
        List<String> symbols = n.path("tickers").valueStream().map(s -> s.asString("")).toList();
        if (title.isEmpty() || time == null || type.equals("legal")) {
            return null;
        }
        boolean release = type.equals("press_release");
        // Their terms allow the whole text of a press release only. For an article they allow the summary and a link.
        String story = Stream.of(release ? "body" : "summary", "summary", "snippet").map(f -> PlainText.of(n.path(f).asString("")))
                .filter(s -> !s.isEmpty()).findFirst().orElse("");
        return new Headline("market-" + n.path("id").asString(title), time, title, n.path("source").path("name").asString("").strip(),
                story.equals(title) ? "" : story, symbols, Headline.link(n.path("url").asString("")), release ? Kind.RELEASE : Kind.ARTICLE);
    }

    /** When it was published, or null. */
    private static Instant time(JsonNode n) {
        try {
            return Instant.parse(n.path("published_at").asString(""));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
