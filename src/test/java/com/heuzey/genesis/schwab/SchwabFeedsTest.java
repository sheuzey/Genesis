package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.AccountState;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.NewsList;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.FakeWebSocketServer.Connection;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class SchwabFeedsTest {

    private static final String ORDERS = """
            [{"orderId":1,"status":"WORKING","orderType":"LIMIT","session":"SEAMLESS","price":10.05,"quantity":100,"remainingQuantity":60,
              "orderLegCollection":[{"instruction":"SELL_SHORT","instrument":{"symbol":"TEST"}}]},
             {"orderId":2,"status":"FILLED","orderType":"LIMIT","price":10.00,"quantity":100,
              "orderLegCollection":[{"instruction":"BUY","instrument":{"symbol":"TEST"}}]},
             {"orderId":3,"status":"WORKING","orderType":"LIMIT","price":5.00,"quantity":100,
              "orderLegCollection":[{"instruction":"BUY","instrument":{"symbol":"OTHER"}}]},
             {"orderId":4,"status":"WORKING","orderType":"LIMIT","session":"NORMAL","price":9.90,"quantity":10,"filledQuantity":0,
              "orderLegCollection":[{"instruction":"BUY","instrument":{"symbol":"TEST"}}],
              "childOrderStrategies":[{"orderStrategyType":"OCO","childOrderStrategies":[
                {"orderId":5,"status":"AWAITING_PARENT_ORDER","orderType":"STOP","session":"NORMAL","stopPrice":9.80,"quantity":10,
                 "orderLegCollection":[{"instruction":"SELL","instrument":{"symbol":"TEST"}}]}]}]}]""";

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> http = new CopyOnWriteArrayList<>();
    private final AtomicInteger activity = new AtomicInteger();
    private volatile String accounts = "[{\"accountNumber\":\"12345678\",\"hashValue\":\"HASH\"}]";
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private volatile boolean refuseMinutes;
    /** Schwab's answer to a request for news: 0 for yes, -1 for none at all. */
    private volatile int newsAnswer;
    private final AtomicInteger connections = new AtomicInteger();
    private volatile int orderStatus = 200;
    private volatile int priceStatus = 200;
    private volatile String prices = "{\"candles\":[" + SchwabHoursTest.day("2020-01-02", 99, 100) + "," + SchwabHoursTest.day("2020-01-03", 90, 95) + "]}";
    private volatile Connection connection;
    private FakeWebSocketServer server;
    private FakeHttp rest;
    private SchwabRest reader;
    private SchwabDepthFeed depth;
    private SchwabAccountFeed account;

    @BeforeEach
    void start() throws Exception {
        server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) {
                connection = c;
                connections.incrementAndGet();
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text).path("requests").path(0);
                requests.add(r.path("service").asString() + " " + r.path("command").asString() + " "
                        + r.path("parameters").path("keys").asString(""));
                int code = r.path("parameters").path("keys").asString("").equals("REFUSED")
                        || refuseMinutes && r.path("service").asString().equals("CHART_EQUITY") ? 19 : 0;
                if (r.path("service").asString().equals("NEWS_HEADLINE")) {
                    code = newsAnswer;
                }
                if (code < 0) {
                    return;
                }
                c.send("{\"response\":[{\"requestid\":\"" + r.path("requestid").asString() + "\",\"content\":{\"code\":" + code + "}}]}");
            }
        });
        rest = new FakeHttp("/", x -> {
            String path = x.getRequestURI().getPath();
            http.add(x.getRequestMethod() + " " + path);
            queries.add(String.valueOf(x.getRequestURI().getRawQuery()));
            int status = path.endsWith("/orders") ? orderStatus : path.endsWith("/pricehistory") ? priceStatus : 200;
            FakeHttp.answer(x, status, path.endsWith("/userPreference")
                    ? "{\"streamerInfo\":[{\"streamerSocketUrl\":\"" + server.uri("/ws") + "\",\"schwabClientCorrelId\":\"CORREL\"}]}"
                    : path.endsWith("/accountNumbers") ? accounts
                    : path.endsWith("/orders") ? ORDERS
                    : path.endsWith("/pricehistory") ? prices
                    : "{\"securitiesAccount\":{\"positions\":[{\"shortQuantity\":50,\"longQuantity\":0,\"averagePrice\":10.10,"
                    + "\"currentDayProfitLoss\":-3.5,\"instrument\":{\"symbol\":\"TEST\"}}]}}");
        });
        secrets.logInToSchwab("A");
        HttpClient client = HttpClient.newHttpClient();
        URI api = rest.uri();
        SchwabAuth auth = new SchwabAuth(client, api, secrets, Clock.systemUTC());
        reader = new SchwabRest(client, api, auth);
        account = new SchwabAccountFeed(reader, new SchwabAccount(reader), Duration.ofMinutes(5));
        depth = new SchwabDepthFeed(l -> SchwabStream.connect(client, reader.userPreference(), auth.accessToken(), l),
                reader, activity::incrementAndGet, Duration.ofMillis(50));
    }

    @AfterEach
    void stop() throws Exception {
        depth.close();
        account.close();
        rest.close();
        server.close();
    }

    private static String data(String service, String content) {
        return "{\"data\":[{\"service\":\"" + service + "\",\"content\":[" + content + "]}]}";
    }

    @Test
    void showsAShortSaleRestrictionFromTheDayBefore() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":94,\"2\":95,\"3\":95,\"11\":94,\"12\":95,\"48\":0,\"49\":1}"));
        until("the restriction", () -> m.shorting() != null && Boolean.TRUE.equals(m.shorting().restricted()));
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"3\":96}"));
        until("the next quote", () -> m.top().last() == 960_000);
        assertEquals(true, m.shorting().restricted());
        MarketState second = new MarketState();
        depth.subscribe("TEST", second);
        assertEquals(true, second.shorting().restricted());
        assertEquals(1, http.stream().filter(r -> r.endsWith("/pricehistory")).count());
    }

    @Test
    void withoutDailyPricesOnlyTodayCounts() throws Exception {
        priceStatus = 500;
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":94,\"2\":95,\"3\":95,\"11\":94,\"12\":95,\"48\":0,\"49\":1}"));
        until("an answer", () -> m.shorting() != null && Boolean.FALSE.equals(m.shorting().restricted()));
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"11\":85}"));
        until("the restriction", () -> Boolean.TRUE.equals(m.shorting().restricted()));
    }

    @Test
    void aFinishedMinuteReachesTheChart() throws Exception {
        List<Bar> minutes = new CopyOnWriteArrayList<>();
        List<Status> states = new CopyOnWriteArrayList<>();
        depth.subscribe("TEST", new DepthListener() {
            @Override
            public void onMinute(Bar minute) {
                minutes.add(minute);
            }

            @Override
            public void onState(FeedEvent.State state) {
                states.add(state.status());
            }

            @Override
            public void onBook(Book book) {
            }

            @Override
            public void onTop(Top top) {
            }

            @Override
            public void onShorting(Shorting shorting) {
            }
        });
        until("live", () -> states.contains(Status.LIVE));
        connection.send(data("CHART_EQUITY", "{\"key\":\"TEST\",\"1\":530,\"2\":10,\"3\":12,\"4\":9,\"5\":11,\"6\":1500,\"7\":1767623460000,\"8\":20458}"));
        until("the minute", () -> !minutes.isEmpty());
        assertEquals(List.of(Bar.of(1_767_623_460, 100_000, 120_000, 90_000, 110_000, 1_500)), minutes);
    }

    private static String headline(String symbol, String id, String title) {
        return data("NEWS_HEADLINE", "{\"key\":\"" + symbol + "\",\"1\":1767623460000,\"2\":\"" + id + "\",\"4\":\"" + title + "\",\"9\":\"Wire\"}");
    }

    private static List<String> titles(NewsList news) {
        return news.newestFirst(Kind.ALL).stream().map(Headline::title).toList();
    }

    @Test
    void newsComesOverTheLaddersConnectionAndAfterIt() throws Exception {
        NewsList news = new NewsList();
        MarketState m = new MarketState();
        // Even if it was asked for first.
        depth.news().subscribe("ZZZ", news);
        until("live", () -> news.state() != null && news.state().status() == Status.LIVE);
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        connection.send(headline("ZZZ", "1", "First"));
        connection.send(headline("ZZZ", "1", "First"));
        connection.send(headline("OTHER", "2", "Not asked for"));
        connection.send(headline("ZZZ", "1", "First, corrected"));
        connection.send(headline("ZZZ", "3", "Second"));
        until("both", () -> titles(news).equals(List.of("First, corrected", "Second")));
        NewsList later = new NewsList();
        depth.news().subscribe("ZZZ", later);
        assertEquals(titles(news), titles(later));
        connection.drop();
        until("a new connection", () -> connections.get() == 2 && requests.getLast().startsWith("NEWS_HEADLINE"));
        assertEquals(List.of("CHART_EQUITY SUBS TEST", "NEWS_HEADLINE SUBS ZZZ"), requests.subList(requests.size() - 2, requests.size()));
        assertEquals(2, titles(news).size());
        depth.news().unsubscribe(news);
        depth.news().unsubscribe(later);
        until("nobody follows it", () -> requests.contains("NEWS_HEADLINE UNSUBS ZZZ"));
        assertEquals(2, connections.get());
        assertEquals(Status.LIVE, m.state().status());
    }

    @Test
    void refusedNewsLeavesTheLadderAloneAndIsAskedForAgain() throws Exception {
        newsAnswer = 11;
        MarketState m = new MarketState();
        NewsList news = new NewsList();
        depth.subscribe("TEST", m);
        depth.news().subscribe("TEST", news);
        until("refused", () -> news.state() != null && news.state().detail().contains("code 11"));
        assertEquals(Status.LIVE, m.state().status());
        newsAnswer = 0;
        until("live", () -> news.state().status() == Status.LIVE);
        assertEquals(1, connections.get());
    }

    @Test
    void newsWithoutAnAnswerStopsAndTheLadderGoesOn() throws Exception {
        newsAnswer = -1;
        MarketState m = new MarketState();
        NewsList news = new NewsList();
        depth.subscribe("TEST", m);
        depth.news().subscribe("TEST", news);
        until("given up", () -> news.state() != null && news.state().status() == Status.FAILED);
        assertEquals(Status.LIVE, m.state().status());
        MarketState other = new MarketState();
        depth.subscribe("OTHER", other);
        until("another symbol", () -> other.state().status() == Status.LIVE);
        assertEquals(1, requests.stream().filter(r -> r.startsWith("NEWS_HEADLINE")).count());
        assertEquals(1, connections.get());
    }

    @Test
    void theLadderWorksWithoutMinutes() throws Exception {
        refuseMinutes = true;
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        assertTrue(requests.contains("CHART_EQUITY SUBS TEST"));
    }

    @Test
    void readsCandlesOfAnySize() throws Exception {
        prices = "{\"candles\":[{\"open\":10,\"high\":12.5,\"low\":9,\"close\":11,\"volume\":1500,\"datetime\":1767623460000},"
                + "{\"open\":10,\"high\":9,\"low\":8,\"close\":9,\"volume\":5,\"datetime\":1767623520000}]}";
        Bar good = Bar.of(1_767_623_460, 100_000, 125_000, 90_000, 110_000, 1_500);
        SchwabPrices history = new SchwabPrices(reader, (symbol, size, before) -> List.of());
        assertEquals(List.of(good), history.minutes("BRK/B", 5, Instant.ofEpochSecond(1_767_000_000)));
        assertTrue(queries.getLast().startsWith("symbol=BRK%2FB&periodType=day&period=1&frequencyType=minute&frequency=5&startDate=1767000000000&endDate="),
                queries.getLast());
        assertTrue(queries.getLast().endsWith("&needExtendedHoursData=true"));
        assertEquals(List.of(good), history.days("TEST"));
        assertTrue(queries.getLast().startsWith("symbol=TEST&periodType=year&period=20&frequencyType=daily&frequency=1&startDate=31554000000&endDate="),
                queries.getLast());
        assertTrue(queries.getLast().endsWith("&needExtendedHoursData=false"));
    }

    @Test
    void readsBothBooksAndMergesPartialQuotes() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        assertEquals(List.of("ADMIN LOGIN ", "ACCT_ACTIVITY SUBS CORREL", "LEVELONE_EQUITIES SUBS TEST",
                "NYSE_BOOK SUBS TEST", "NASDAQ_BOOK SUBS TEST", "CHART_EQUITY SUBS TEST"), requests);
        connection.send(data("NYSE_BOOK", "{\"key\":\"TEST\",\"2\":[{\"0\":10.01,\"1\":300}],\"3\":[{\"0\":10.03,\"1\":200},{\"0\":0,\"1\":5}]}"));
        connection.send(data("NASDAQ_BOOK", "{\"key\":\"OLD\",\"2\":[{\"0\":99,\"1\":1}],\"3\":[]}"));
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":10.01,\"2\":10.03,\"3\":10.02,\"8\":5000}"));
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"2\":10.04}"));
        until("the second quote", () -> m.top() != null && m.top().ask() == 100_400);
        assertEquals(100_100, m.top().bid());
        assertEquals(100_200, m.top().last());
        assertEquals(5000, m.top().volume());
        assertEquals(1, m.books().size());
        assertEquals(1, m.books().iterator().next().asks().size());
        connection.send(data("ACCT_ACTIVITY", "{\"key\":\"CORREL\",\"1\":\"12345678\"}"));
        until("the order change", () -> activity.get() == 1);
    }

    @Test
    void reconnectsAfterALossAndClearsWhatItShowed() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        connection.send(data("NYSE_BOOK", "{\"key\":\"TEST\",\"2\":[{\"0\":10.01,\"1\":300}],\"3\":[]}"));
        until("the book", () -> !m.books().isEmpty());
        Connection first = connection;
        first.drop();
        until("a new connection", () -> connection != first && m.state().status() == Status.LIVE);
        assertTrue(m.books().isEmpty());
    }

    @Test
    void withoutALoginItAsksForOneAndWorksOnceLoggedIn() throws Exception {
        secrets.delete("schwab-tokens");
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("failure", () -> m.state().status() == Status.FAILED);
        assertTrue(m.state().detail().contains("Not logged in"));
        secrets.logInToSchwab("A");
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
    }

    @Test
    void readsTheShortPositionAndEveryOpenOrderIncludingBrackets() throws Exception {
        AccountState a = new AccountState();
        account.follow("TEST", a);
        until("the account", () -> a.snapshot() != null);
        AccountFeed.Snapshot s = a.snapshot();
        assertEquals(new BigDecimal("-50"), s.position().shares());
        assertEquals(new BigDecimal("-3.5"), s.position().dayGain());
        assertEquals(List.of(
                new Order("1", Side.SELL, "SELL_SHORT", "LMT", Px.of(new BigDecimal("10.05")), new BigDecimal("60"), true, false),
                new Order("4", Side.BUY, "BUY", "LMT", Px.of(new BigDecimal("9.90")), new BigDecimal("10"), false, false),
                new Order("5", Side.SELL, "SELL", "STP LINKED", Px.of(new BigDecimal("9.80")), new BigDecimal("10"), false, true)), s.orders());
        assertTrue(http.stream().allMatch(r -> r.startsWith("GET ")));
    }

    @Test
    void aFailedReadMakesThePositionUnknownWithoutNamingTheAccount() throws Exception {
        AccountState a = new AccountState();
        account.follow("TEST", a);
        until("the account", () -> a.snapshot() != null);
        orderStatus = 500;
        account.refresh();
        until("unknown", () -> a.unknown() != null);
        assertNull(a.snapshot());
        assertEquals("Schwab answered HTTP 500 for orders", a.unknown());
    }

    @Test
    void severalAccountsAreRefusedRatherThanGuessed() throws Exception {
        accounts = "[{\"hashValue\":\"A\"},{\"hashValue\":\"B\"}]";
        AccountState a = new AccountState();
        account.follow("TEST", a);
        until("the refusal", () -> a.unknown() != null && a.unknown().contains("has 2"));
        assertTrue(http.stream().noneMatch(r -> r.contains("/orders")));
    }

    @Test
    void aSecondSymbolIsAddedWithoutReplacingTheFirst() throws Exception {
        MarketState m = new MarketState();
        MarketState other = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        requests.clear();
        depth.subscribe("OTHER", other);
        until("the other", () -> other.state().status() == Status.LIVE);
        assertEquals(List.of("LEVELONE_EQUITIES ADD OTHER", "NYSE_BOOK ADD OTHER", "NASDAQ_BOOK ADD OTHER", "CHART_EQUITY ADD OTHER"), requests);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":10.01,\"2\":10.03,\"3\":10.02},{\"key\":\"OTHER\",\"1\":20.01,\"2\":20.03,\"3\":20.02}"));
        until("both quotes", () -> m.top() != null && other.top() != null);
        assertEquals(100_100, m.top().bid());
        assertEquals(200_100, other.top().bid());

        requests.clear();
        depth.unsubscribe(other);
        until("the end", () -> requests.size() == 4);
        assertEquals("LEVELONE_EQUITIES UNSUBS OTHER", requests.getFirst());
        assertEquals(Status.LIVE, m.state().status());
    }

    @Test
    void aSecondWindowOnTheSameSymbolStartsWithWhatIsKnown() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":10.01,\"2\":10.03,\"3\":10.02}"));
        connection.send(data("NYSE_BOOK", "{\"key\":\"TEST\",\"2\":[{\"0\":10.01,\"1\":300}],\"3\":[]}"));
        until("the book", () -> !m.books().isEmpty());
        int before = requests.size();
        MarketState second = new MarketState();
        depth.subscribe("TEST", second);
        assertEquals(Status.LIVE, second.state().status());
        assertEquals(100_100, second.top().bid());
        assertEquals(1, second.books().size());

        depth.unsubscribe(m);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"2\":10.04}"));
        until("the new ask", () -> second.top().ask() == 100_400);
        assertEquals(100_300, m.top().ask());
        assertEquals(before, requests.size());
    }

    @Test
    void aSymbolDroppedAndWantedAgainAtOnceComesBack() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        for (int i = 0; i < 20; i++) {
            MarketState next = new MarketState();
            depth.unsubscribe(m);
            depth.subscribe("TEST", next);
            until("live again", () -> next.state().status() == Status.LIVE);
            depth.unsubscribe(next);
            depth.subscribe("TEST", m);
            until("live once more", () -> m.state().status() == Status.LIVE);
        }
    }

    @Test
    void oneRefusedSymbolLeavesTheOthersAlone() throws Exception {
        MarketState m = new MarketState();
        MarketState bad = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        Connection first = connection;
        depth.subscribe("REFUSED", bad);
        until("the refusal", () -> bad.state().status() == Status.RECONNECTING);
        assertEquals(Status.LIVE, m.state().status());
        assertSame(first, connection);
    }

    @Test
    void oneAccountReadServesEveryWindow() throws Exception {
        AccountState a = new AccountState();
        AccountState b = new AccountState();
        account.follow("TEST", a);
        account.follow("OTHER", b);
        until("both", () -> a.snapshot() != null && b.snapshot() != null);
        assertEquals("OTHER", b.snapshot().symbol());
        assertEquals(1, b.snapshot().orders().size());
        Thread.sleep(700);
        int before = http.size();
        account.refresh();
        until("a read", () -> http.size() >= before + 2);
        Thread.sleep(300);
        assertEquals(before + 2, http.size());
    }
}
