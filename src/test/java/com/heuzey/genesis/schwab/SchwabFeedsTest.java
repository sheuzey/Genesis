package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.AccountState;
import com.heuzey.genesis.ladder.MarketState;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.FakeWebSocketServer.Connection;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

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
    private volatile int orderStatus = 200;
    private volatile Connection connection;
    private FakeWebSocketServer server;
    private HttpServer rest;
    private SchwabDepthFeed depth;
    private SchwabAccountFeed account;

    @BeforeEach
    void start() throws Exception {
        server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) {
                connection = c;
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text).path("requests").path(0);
                requests.add(r.path("service").asString() + " " + r.path("command").asString() + " "
                        + r.path("parameters").path("keys").asString(""));
                int code = r.path("parameters").path("keys").asString("").equals("REFUSED") ? 19 : 0;
                c.send("{\"response\":[{\"requestid\":\"" + r.path("requestid").asString() + "\",\"content\":{\"code\":" + code + "}}]}");
            }
        });
        rest = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        rest.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            http.add(x.getRequestMethod() + " " + path);
            int status = path.endsWith("/orders") ? orderStatus : 200;
            byte[] body = (path.endsWith("/userPreference")
                    ? "{\"streamerInfo\":[{\"streamerSocketUrl\":\"" + server.uri("/ws") + "\",\"schwabClientCorrelId\":\"CORREL\"}]}"
                    : path.endsWith("/accountNumbers") ? accounts
                    : path.endsWith("/orders") ? ORDERS
                    : "{\"securitiesAccount\":{\"positions\":[{\"shortQuantity\":50,\"longQuantity\":0,\"averagePrice\":10.10,"
                    + "\"currentDayProfitLoss\":-3.5,\"instrument\":{\"symbol\":\"TEST\"}}]}}").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        rest.start();
        logIn();
        HttpClient client = HttpClient.newHttpClient();
        URI api = URI.create("http://127.0.0.1:" + rest.getAddress().getPort());
        SchwabAuth auth = new SchwabAuth(client, api, secrets, Clock.systemUTC());
        SchwabRest reader = new SchwabRest(client, api, auth);
        account = new SchwabAccountFeed(reader, new SchwabAccount(reader), Duration.ofMinutes(5));
        depth = new SchwabDepthFeed(l -> SchwabStream.connect(client, reader.userPreference(), auth.accessToken(), l),
                activity::incrementAndGet, Duration.ofMillis(50));
    }

    private void logIn() {
        secrets.write("schwab-tokens", "{\"access\":\"A\",\"refresh\":\"R\",\"accessExpires\":"
                + Instant.now().plusSeconds(1800).toEpochMilli() + ",\"loginAt\":" + Instant.now().toEpochMilli() + "}");
    }

    @AfterEach
    void stop() throws Exception {
        depth.close();
        account.close();
        rest.stop(0);
        server.close();
    }

    private static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "timed out waiting for " + what);
            Thread.sleep(5);
        }
    }

    private static String data(String service, String content) {
        return "{\"data\":[{\"service\":\"" + service + "\",\"content\":[" + content + "]}]}";
    }

    @Test
    void readsBothBooksAndMergesPartialQuotes() throws Exception {
        MarketState m = new MarketState();
        depth.subscribe("TEST", m);
        until("live", () -> m.state().status() == Status.LIVE);
        assertEquals(List.of("ADMIN LOGIN ", "ACCT_ACTIVITY SUBS CORREL", "LEVELONE_EQUITIES SUBS TEST",
                "NYSE_BOOK SUBS TEST", "NASDAQ_BOOK SUBS TEST"), requests);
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
        assertTrue(m.state().detail().contains("./measure login"));
        logIn();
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
        assertEquals(List.of("LEVELONE_EQUITIES ADD OTHER", "NYSE_BOOK ADD OTHER", "NASDAQ_BOOK ADD OTHER"), requests);
        connection.send(data("LEVELONE_EQUITIES", "{\"key\":\"TEST\",\"1\":10.01,\"2\":10.03,\"3\":10.02},{\"key\":\"OTHER\",\"1\":20.01,\"2\":20.03,\"3\":20.02}"));
        until("both quotes", () -> m.top() != null && other.top() != null);
        assertEquals(100_100, m.top().bid());
        assertEquals(200_100, other.top().bid());

        requests.clear();
        depth.unsubscribe(other);
        until("the end", () -> requests.size() == 3);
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
