package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.NewsList;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Print;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.FakeWebSocketServer.Connection;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** Old prices and news from a fake Alpaca. */
class AlpacaArchiveTest {

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile Function<String, String> answer = q -> "{}";
    private FakeHttp http;
    private AlpacaRest rest;

    @BeforeEach
    void start() throws Exception {
        http = new FakeHttp("/", x -> {
            String query = x.getRequestURI().getQuery();
            queries.add(x.getRequestMethod() + " " + x.getRequestURI().getPath() + "?" + query);
            boolean known = "ALPACAID".equals(x.getRequestHeaders().getFirst("APCA-API-KEY-ID"))
                    && "ALPACASECRET".equals(x.getRequestHeaders().getFirst("APCA-API-SECRET-KEY"));
            FakeHttp.answer(x, known ? status : 401, status == 200 ? answer.apply(query) : "{\"message\":\"not in your plan\"}");
        });
        rest = new AlpacaRest(HttpClient.newHttpClient(), http.uri(), secrets);
        secrets.write(AlpacaStream.KEY_ID, "ALPACAID");
        secrets.write(AlpacaStream.SECRET, "ALPACASECRET");
    }

    @AfterEach
    void stop() {
        http.close();
    }

    private static String article(int id, String time, String more) {
        return "{\"id\":" + id + ",\"headline\":\"Article " + id + "\",\"created_at\":\"" + time + "\",\"updated_at\":\"" + time + "\",\"source\":\"benzinga\"" + more + "}";
    }

    private static String page(String next, String... articles) {
        return "{\"news\":[" + String.join(",", articles) + "],\"next_page_token\":" + (next == null ? "null" : "\"" + next + "\"") + "}";
    }

    @Test
    void olderCandlesComeOldestFirst() throws Exception {
        answer = q -> """
                {"bars":{"BRK.B":[{"t":"2024-03-04T14:35:00Z","o":10,"h":12.5,"l":9,"c":11,"v":1000,"n":5,"vw":11.25},
                 {"t":"2024-03-04T14:32:00Z","o":10,"h":9,"l":8,"c":9,"v":5,"n":5,"vw":9},
                 {"t":"2024-03-04T14:30:00Z","o":9.5,"h":10,"l":9.4,"c":10,"v":300,"n":5}]},"next_page_token":"x"}""";
        List<Bar> bars = new AlpacaPrices(rest).older("BRK/B", 5, Instant.parse("2024-03-05T05:00:00Z"));
        long open = Instant.parse("2024-03-04T14:30:00Z").getEpochSecond();
        assertEquals(List.of(Bar.of(open, 95_000, 100_000, 94_000, 100_000, 300),
                new Bar(open + 300, 100_000, 125_000, 90_000, 110_000, 1_000, 112_500_000)), bars);
        assertEquals(List.of("GET /v2/stocks/bars?symbols=BRK.B&timeframe=5Min&start=2016-01-01&end=2024-03-05T04:59:59Z&limit=10000"
                + "&adjustment=split&feed=sip&sort=desc"), queries);
        answer = q -> "{\"bars\":{},\"next_page_token\":null}";
        assertEquals(List.of(), new AlpacaPrices(rest).older("TEST", 60, Instant.parse("2016-01-02T00:00:00Z")));
        assertTrue(queries.getLast().contains("timeframe=1Hour"));
    }

    @Test
    void candlesSinceAMomentComeWithAllPages() throws Exception {
        answer = q -> q.contains("page_token=b=2") ? "{\"bars\":{\"SPY\":[{\"t\":\"2026-12-31T21:00:00Z\",\"o\":9.5,\"h\":10,\"l\":9.4,\"c\":10,\"v\":300}]},\"next_page_token\":null}"
                : "{\"bars\":{\"SPY\":[{\"t\":\"2026-12-31T21:01:00Z\",\"o\":9.5,\"h\":10,\"l\":9.4,\"c\":10,\"v\":100}]},\"next_page_token\":\"b=2\"}";
        assertEquals(List.of(100L, 300L), new AlpacaPrices(rest).since("SPY", 1, Instant.parse("2026-12-31T05:00:00Z")).stream().map(Bar::volume).toList());
        assertEquals("GET /v2/stocks/bars?symbols=SPY&timeframe=1Min&start=2026-12-31T05:00:00Z&limit=10000&adjustment=split&feed=sip&sort=desc", queries.getFirst());
        assertEquals(2, queries.size());
    }

    @Test
    void aRefusalSaysWhyWithoutTheKeys() {
        status = 403;
        IOException e = assertThrows(ServiceException.class, () -> new AlpacaPrices(rest).older("TEST", 1, Instant.now()));
        assertEquals("Alpaca answered HTTP 403 for older prices: not in your plan", e.getMessage());
        status = 200;
        secrets.write(AlpacaStream.SECRET, "OTHER");
        // The old keys are gone after the refusal, so these are read again.
        assertThrows(ServiceException.class, () -> new AlpacaPrices(rest).older("TEST", 1, Instant.now()));
        secrets.write(AlpacaStream.SECRET, "ALPACASECRET");
        assertDoesNotThrow(() -> new AlpacaPrices(rest).older("TEST", 1, Instant.now()));
    }

    @Test
    void newsGoesBackPageByPageAndNewArticlesFollow() throws Exception {
        List<String> added = new CopyOnWriteArrayList<>(List.of(article(9, "2026-01-05T15:00:00Z", "")));
        answer = q -> q.contains("page_token=older") ? page(null, article(1, "2025-06-01T12:00:00Z", ""))
                : q.contains("start=2015-01-01") ? page("older=", added.getFirst(), article(8, "2026-01-02T15:00:00Z", ""))
                : page(null, added.toArray(String[]::new));
        NewsList list = new NewsList();
        NewsList second = new NewsList();
        try (AlpacaNews news = new AlpacaNews(rest, Duration.ofMillis(20))) {
            news.subscribe("TEST", list);
            until("the first page", () -> list.newestFirst(Kind.ALL).size() == 2 && list.state().status() == Status.LIVE);
            assertEquals("GET /v1beta1/news?symbols=TEST&start=2015-01-01&sort=desc&limit=50&include_content=true", queries.getFirst());
            added.addFirst(article(10, "2026-01-05T15:30:00Z", ""));
            until("a new one", () -> list.newestFirst(Kind.ALL).getFirst().title().equals("Article 10"));
            until("asking from there", () -> queries.getLast().contains("start=2026-01-05T15:30:00Z"));
            news.more("TEST", Kind.ALL);
            until("older ones", () -> list.newestFirst(Kind.ALL).size() == 4);
            news.more("TEST", Kind.ALL);
            news.more("OTHER", Kind.ALL);
            news.subscribe("TEST", second);
            assertEquals(4, second.newestFirst(Kind.ALL).size());
            until("another round", () -> queries.getLast().contains("start=2026"));
            assertEquals(1, queries.stream().filter(q -> q.contains("page_token=older=")).count(), "nothing is left after the last page");
            news.unsubscribe(list);
            news.unsubscribe(second);
            Thread.sleep(60);
            int asked = queries.size();
            Thread.sleep(80);
            assertEquals(asked, queries.size(), "nobody listens any more");
        }
    }

    @Test
    void newArticlesComeFromTheStreamAndWithoutItByAsking() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        List<Connection> open = new CopyOnWriteArrayList<>();
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicBoolean trades = new AtomicBoolean();
        List<String> found = new CopyOnWriteArrayList<>();
        answer = q -> page(null, found.toArray(String[]::new));
        try (FakeWebSocketServer server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) throws Exception {
                requests.add(head.lines().findFirst().orElseThrow());
                c.send("[{\"T\":\"success\",\"msg\":\"authenticated\"}]");
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                requests.add(text);
                c.send(allowed.get() ? "[{\"T\":\"subscription\"}]" : "[{\"T\":\"error\",\"code\":409,\"msg\":\"insufficient subscription\"}]");
                open.add(c);
            }
        })) {
            HttpClient client = HttpClient.newHttpClient();
            AlpacaStream.Connector connector = l -> AlpacaStream.news(client, server.uri("/v2/"), secrets, l);
            NewsList list = new NewsList();
            try (AlpacaNews news = new AlpacaNews(rest, Duration.ofHours(1), connector, trades::get, Duration.ofMillis(20))) {
                news.subscribe("BRK/B", list);
                until("the archive", () -> list.state().status() == Status.LIVE);
                Thread.sleep(80);
                assertEquals(List.of(), requests, "it waits for the trades, which matter more");
                trades.set(true);
                until("the stream", () -> !open.isEmpty());
                assertEquals(List.of("GET /v1beta1/news HTTP/1.1", "{\"action\":\"subscribe\",\"news\":[\"BRK.B\"]}"), requests);
                until("another look at the archive", () -> queries.size() == 2);
                open.getFirst().send("[{\"T\":\"n\"," + article(4, "2026-01-05T15:00:00Z", ",\"symbols\":[\"OTHER\"]").substring(1) + "]");
                open.getFirst().send("[{\"T\":\"n\"," + article(3, "2026-01-05T15:00:00Z", ",\"symbols\":[\"OTHER\",\"BRK.B\"]").substring(1) + "]");
                until("the new one", () -> !list.newestFirst(Kind.ALL).isEmpty());
                assertEquals(List.of("Article 3"), list.newestFirst(Kind.ALL).stream().map(Headline::title).toList());
                assertEquals(2, queries.size(), "nobody asked for it");
            }
            allowed.set(false);
            found.add(article(5, "2026-01-05T15:00:00Z", ""));
            NewsList other = new NewsList();
            try (AlpacaNews news = new AlpacaNews(rest, Duration.ofMillis(20), connector, trades::get, Duration.ofMillis(20))) {
                news.subscribe("TEST", other);
                until("the refusal", () -> open.size() == 2);
                found.addFirst(article(6, "2026-01-05T16:00:00Z", ""));
                until("the new one", () -> other.newestFirst(Kind.ALL).size() == 2);
                assertEquals(Status.LIVE, other.state().status(), "nothing is missing");
            }
        }
    }

    @Test
    void newsSaysWhatIsWrong() throws Exception {
        NewsList list = new NewsList();
        status = 500;
        try (AlpacaNews news = new AlpacaNews(rest, Duration.ofMillis(20))) {
            news.subscribe("TEST", list);
            until("trouble", () -> list.state().status() == Status.RECONNECTING);
            assertEquals("Alpaca answered HTTP 500 for news: not in your plan", list.state().detail());
            Thread.sleep(80);
            assertEquals(1, queries.size(), "it waits before the next try");
        }
        secrets.values.clear();
        NewsList other = new NewsList();
        try (AlpacaNews news = new AlpacaNews(new AlpacaRest(HttpClient.newHttpClient(), http.uri(), secrets))) {
            news.subscribe("TEST", other);
            until("no keys", () -> other.state().status() == Status.FAILED);
            assertEquals("No Alpaca keys stored", other.state().detail());
        }
    }

    private static Headline read(String json) {
        return AlpacaNews.headline(Json.MAPPER.readTree(json));
    }

    @Test
    void readsAnArticle() {
        assertEquals(new Headline("alpaca-7", Instant.parse("2026-01-05T15:00:00Z"), "Article 7", "Benzinga", "It’s up.\n\nMore.", List.of("TEST", "OTHER"),
                        URI.create("https://example.com/a")),
                read(article(7, "2026-01-05T15:00:00Z", ",\"content\":\"<p>It&#8217;s up.</p><p>More.</p>\",\"summary\":\"Short\","
                        + "\"symbols\":[\"TEST\",\"OTHER\"],\"url\":\"https://example.com/a\"")));
        Headline summary = read(article(7, "2026-01-05T15:00:00Z", ",\"content\":\"\",\"summary\":\"Short\",\"url\":\"javascript:alert(1)\""));
        assertEquals("Short", summary.story());
        assertNull(summary.link());
        assertFalse(read(article(7, "2026-01-05T15:00:00Z", ",\"summary\":\"Article 7\",\"url\":null")).hasMore());
        assertNull(read("{\"id\":1,\"headline\":\"No time\"}"));
    }

    private static String trade(String time, String more) {
        return "{\"t\":\"" + time + "\",\"x\":\"V\",\"p\":10.5,\"s\":100,\"i\":1,\"z\":\"C\"" + more + "}";
    }

    @Test
    void tradesComeNewestFirstUntilThereIsAWholeCandle() throws Exception {
        answer = q -> !q.contains("page_token")
                ? "{\"trades\":{\"SPY\":[" + trade("2026-12-31T20:59:59.5Z", ",\"c\":[\"@\"]") + "," + trade("2026-12-31T20:59:58Z", ",\"c\":[\"@\",\"I\"]") + "," + trade("2026-12-31T20:59:57Z", ",\"c\":[\"@\"],\"u\":\"canceled\"") + "]},\"next_page_token\":\"2\"}"
                : "{\"trades\":{\"SPY\":[" + trade("2026-12-31T20:59:40Z", ",\"c\":[\"B\"]") + "]},\"next_page_token\":\"3\"}";
        PriceHistory.Trades trades = new AlpacaPrices(rest).trades("SPY", Instant.parse("2026-12-31T05:00:00Z"), Instant.parse("2026-12-31T21:00:00Z"));
        assertEquals(List.of("GET /v2/stocks/trades?symbols=SPY&start=2026-12-31T05:00:00Z&end=2026-12-31T20:59:59.999999999Z&limit=10000&feed=sip&sort=desc",
                "GET /v2/stocks/trades?symbols=SPY&start=2026-12-31T05:00:00Z&end=2026-12-31T20:59:59.999999999Z&limit=10000&feed=sip&sort=desc&page_token=2"), queries);
        assertFalse(trades.isWhole());
        long end = Instant.parse("2026-12-31T21:00:00Z").getEpochSecond() * 1_000_000_000L;
        assertEquals(List.of(new Print(end - 500_000_000L, 105_000, 100, true, true), new Print(end - 2_000_000_000L, 105_000, 100, false, true),
                new Print(end - 20_000_000_000L, 105_000, 100, false, false)), trades.prints());
        answer = q -> "{\"trades\":{},\"next_page_token\":null}";
        assertEquals(new PriceHistory.Trades(List.of(), true), new AlpacaPrices(rest).trades("SPY", Instant.EPOCH, Instant.parse("2026-12-31T21:00:00Z")));
    }
}
