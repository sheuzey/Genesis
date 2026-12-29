package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.FakeSchwab;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the whole tool against fake Schwab and Alpaca servers. */
class MeasureEndToEndTest {

    @TempDir
    Path dir;
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> httpMethods = new CopyOnWriteArrayList<>();
    private final Set<String> services = ConcurrentHashMap.newKeySet();
    private volatile String refuse = "";
    private volatile boolean dropAfterBooks;
    private volatile boolean noHalts;
    private FakeHttp http;
    private FakeWebSocketServer schwab;
    private FakeWebSocketServer alpaca;
    private FakeWebSocketServer market;

    @BeforeEach
    void start() throws Exception {
        schwab = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(FakeWebSocketServer.Connection c, String head) {
            }

            @Override
            public void received(FakeWebSocketServer.Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text).path("requests").path(0);
                String service = r.path("service").asString();
                boolean ok = !service.equals(refuse) && (!service.equals("ADMIN")
                        || r.path("parameters").path("Authorization").asString().equals("ACCESSTOKEN"));
                services.add(service);
                c.send("{\"response\":[{\"service\":\"" + service + "\",\"requestid\":\"" + r.path("requestid").asString()
                        + "\",\"command\":\"" + r.path("command").asString() + "\",\"content\":{\"code\":" + (ok ? 0 : 3)
                        + ",\"msg\":\"" + (ok ? "ok" : "denied") + "\"}}]}");
                if (!ok || service.equals("ADMIN")) {
                    return;
                }
                if (service.equals("NEWS_HEADLINE")) {
                    String symbol = r.path("parameters").path("keys").asString();
                    for (String id : List.of("1", "2", "2")) {
                        c.send("{\"data\":[{\"service\":\"NEWS_HEADLINE\",\"content\":[{\"key\":\"" + symbol + "\",\"1\":176762346000" + id + ",\"2\":\"" + id
                                + "\",\"3\":\"A\",\"4\":\"Headline " + id + "\",\"9\":\"Wire\",\"10\":\"" + (id.equals("1") ? "" : "<p>Story</p>") + "\"}]}]}");
                    }
                    return;
                }
                for (int i = 0; i < 5; i++) {
                    long now = Instant.now().toEpochMilli();
                    String content = service.equals("LEVELONE_EQUITIES")
                            ? "{\"key\":\"TEST\",\"1\":10.01,\"3\":10.02,\"34\":" + now + ",\"35\":" + now + ",\"48\":0,\"49\":1}"
                            : "{\"key\":\"TEST\",\"1\":" + now + ",\"2\":[{\"0\":10.01,\"1\":200,\"2\":1,\"3\":[{\"0\":\"X\",\"1\":200}]}],\"3\":[]}";
                    c.send("{\"notify\":[{\"heartbeat\":\"" + now + "\"}]}");
                    c.send("{\"data\":[{\"service\":\"" + service + "\",\"timestamp\":" + now + ",\"command\":\"SUBS\",\"content\":[" + content + "]}]}");
                    Thread.sleep(10);
                }
                if (dropAfterBooks && service.equals("NASDAQ_BOOK")) {
                    c.drop();
                }
            }
        });
        alpaca = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(FakeWebSocketServer.Connection c, String head) throws Exception {
                c.send("[{\"T\":\"success\",\"msg\":\"connected\"}]");
                boolean ok = head.contains("ALPACAID") && head.contains("ALPACASECRET");
                c.send(ok ? "[{\"T\":\"success\",\"msg\":\"authenticated\"}]" : "[{\"T\":\"error\",\"code\":402,\"msg\":\"auth failed\"}]");
            }

            @Override
            public void received(FakeWebSocketServer.Connection c, String text) throws Exception {
                if (text.contains("statuses") || text.contains("imbalances") || text.contains("lulds")) {
                    halts(c, text);
                    return;
                }
                if (text.contains("news")) {
                    c.send("[{\"T\":\"subscription\",\"news\":[\"*\"]}]");
                    Thread.sleep(150);
                    for (String title : List.of("Two reports results", "Only here")) {
                        c.send("[{\"T\":\"n\",\"id\":1,\"headline\":\"" + title + "\",\"created_at\":\"" + Instant.now() + "\",\"symbols\":[\"TEST\"],\"source\":\"benzinga\"}]");
                    }
                    return;
                }
                c.send("[{\"T\":\"subscription\",\"trades\":[\"TEST\"],\"quotes\":[\"TEST\"]}]");
                c.send("[{\"T\":\"t\",\"S\":\"TEST\",\"p\":10.02,\"s\":5,\"t\":\"" + Instant.now()
                        + "\"},{\"T\":\"q\",\"S\":\"TEST\",\"t\":\"" + Instant.now() + "\"}]");
            }
        });
        market = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(FakeWebSocketServer.Connection c, String head) {
            }

            @Override
            public void received(FakeWebSocketServer.Connection c, String text) throws Exception {
                if (text.contains("auth")) {
                    c.send("{\"type\":\"welcome\"}");
                    return;
                }
                c.send("{\"type\":\"subscribed\",\"channels\":[\"type:press_release\"],\"total\":1}");
                Instant now = Instant.now();
                String article = "{\"type\":\"article\",\"data\":{\"id\":\"%s\",\"title\":\"%s\",\"published_at\":\"%s\",\"type\":\"press_release\",\"source\":{\"name\":\"Business Wire\"}}}";
                c.send(article.formatted("a", "Old one", now.minusSeconds(600)));
                c.send(article.formatted("b", "One names a chair", now));
                c.send(article.formatted("c", "Two Reports Results", now.plusMillis(1)));
                c.send(article.formatted("c", "Two Reports Results", now));
            }
        });
        http = new FakeHttp("/", x -> {
            httpMethods.add(x.getRequestMethod());
            String body = switch (x.getRequestURI().getPath()) {
                case "/trader/v1/userPreference" -> "{\"streamerInfo\":[{\"streamerSocketUrl\":\"" + schwab.uri("/ws")
                        + "\",\"schwabClientCustomerId\":\"CUSTOMERID\",\"schwabClientCorrelId\":\"b\",\"schwabClientChannel\":\"c\",\"schwabClientFunctionId\":\"d\"}]}";
                case "/marketdata/v1/markets" -> "{\"equity\":{\"EQ\":{\"sessionHours\":{\"preMarket\":[{\"start\":\"07:00\",\"end\":\"09:30\"}]}}}}";
                default -> "[]";
            };
            FakeHttp.answer(x, 200, body);
        });
        secrets.logInToSchwab("ACCESSTOKEN");
        secrets.write(SchwabAuth.APP_KEY, "APPKEY");
        secrets.write(SchwabAuth.APP_SECRET, "APPSECRET");
        secrets.write(AlpacaStream.KEY_ID, "ALPACAID");
        secrets.write(AlpacaStream.SECRET, "ALPACASECRET");
    }

    @AfterEach
    void stop() throws Exception {
        http.close();
        schwab.close();
        alpaca.close();
        market.close();
    }

    /** Statuses come for all stocks, price limits only for single ones. */
    private void halts(FakeWebSocketServer.Connection c, String text) throws Exception {
        if (noHalts || text.contains("lulds") && text.contains("*")) {
            c.send("[{\"T\":\"error\",\"code\":410,\"msg\":\"invalid subscribe action for this feed\"}]");
            return;
        }
        c.send("[{\"T\":\"subscription\"}]");
        if (text.contains("lulds")) {
            c.send("[{\"T\":\"l\",\"S\":\"SPY\",\"u\":3.24,\"d\":2.65,\"i\":\"B\",\"t\":\"2026-12-28T15:00:00Z\",\"z\":\"C\"}]");
            c.send("[{\"T\":\"s\",\"S\":\"SPY\",\"sc\":\"P\",\"sm\":\"Volatility Trading Pause\",\"rc\":\"LUDP\",\"rm\":\"Paused\",\"t\":\"2026-12-28T15:01:00Z\",\"z\":\"C\"}]");
            c.send("[{\"T\":\"i\",\"S\":\"SPY\",\"p\":3.24,\"z\":\"C\",\"t\":\"2026-12-28T15:01:00.1Z\"},{\"T\":\"i\",\"S\":\"ELSE\",\"p\":9.12,\"z\":\"C\",\"t\":\"2026-12-28T15:01:00.1Z\"}]");
        }
    }

    private Access access() {
        return Access.of(HttpClient.newHttpClient(), secrets, http.uri(), alpaca.uri("/v2/"), http.uri(), http.uri(), market.uri("/v1/stream"), http.uri(), http.uri(), http.uri(), dir);
    }

    private String measure(Duration length, boolean useSchwab, boolean useAlpaca) throws Exception {
        new FeedRun(access(), "TEST", length).measure(useSchwab, useAlpaca, "iex");
        return Files.readString(dir.resolve("docs/feed-measurements.md"));
    }

    private String capture() throws Exception {
        try (var files = Files.list(dir.resolve("local/captures"))) {
            return Files.readString(files.findFirst().orElseThrow());
        }
    }

    @Test
    void measuresEveryFeedReadOnlyAndLeaksNoSecrets() throws Exception {
        String report = measure(Duration.ofMillis(700), true, true);
        assertEquals(Set.of("ADMIN", "LEVELONE_EQUITIES", "NYSE_BOOK", "NASDAQ_BOOK", "CHART_EQUITY"), services);
        assertTrue(report.contains("| NYSE_BOOK | 4 |"), report);
        assertTrue(report.contains("| LEVELONE_EQUITIES, bid or ask | 4 |"), report);
        assertTrue(report.contains("| Alpaca iex trades | 1 |"), report);
        assertTrue(report.contains("49 (shortable) = `1`"), report);
        assertTrue(report.contains("preMarket 07:00 to 09:30"), report);
        assertTrue(report.contains("Venues: X."), report);
        String capture = capture();
        assertEquals(22, capture.lines().count());
        for (String secret : List.of("ACCESSTOKEN", "REFRESHTOKEN", "APPKEY", "APPSECRET", "ALPACAID", "ALPACASECRET", "CUSTOMERID")) {
            assertFalse(report.contains(secret) || capture.contains(secret), secret);
        }
        assertEquals(Set.of("GET"), Set.copyOf(httpMethods));
    }

    @Test
    void newsIsListedForTwoSymbols() throws Exception {
        new NewsCheck(access()).list("TEST", Duration.ofMillis(300));
        String capture = capture();
        assertEquals(6, capture.lines().count());
        assertEquals(3, capture.lines().filter(l -> l.contains("\"key\":\"AAPL\"")).count());
        List<JsonNode> messages = capture.lines().limit(3).map(Json.MAPPER::readTree).toList();
        String report = NewsReport.ofMessages("TEST", messages);
        assertTrue(report.startsWith("TEST: 2 different headlines"), report);
        assertTrue(report.contains("With a story: 1, with a link: 0"), report);
        assertTrue(report.contains("Messages: 3, with web page markup: 2"), report);
        assertTrue(report.contains("Sources: {Wire=2}"), report);
        assertTrue(report.contains("Headline 2 (Wire)"), report);
        assertEquals("X: no headlines", NewsReport.of("X", List.of()));
        assertEquals(Set.of("ADMIN", "NEWS_HEADLINE"), services);
        assertEquals(Set.of("GET"), Set.copyOf(httpMethods));
    }

    @Test
    void comparesHowFastTheNewsArrives() throws Exception {
        String alone = new NewsCheck(access()).speed(Duration.ofMillis(400));
        assertTrue(alone.startsWith("Alpaca: 2 published during this time."), alone);
        secrets.write(MarketNewsRest.KEY, "MARKETKEY");
        String report = new NewsCheck(access()).speed(Duration.ofMillis(500));
        assertTrue(report.startsWith("MarketNewsAPI: 2 published during this time. Half were here within 0."), report);
        assertTrue(report.contains("Alpaca: 2 published"), report);
        assertTrue(report.contains("From both: 1. MarketNewsAPI was first with 1, Alpaca with 0. Typically 0."), report);
    }

    @Test
    void saysWhatAlpacaSendsAboutHalts() throws Exception {
        String report = new HaltCheck(access()).listen("iex", Duration.ofMillis(400));
        assertEquals("Trading statuses: 1. Price limits: 1 messages for 1 stocks. Imbalance prices: 2, 1 of them equal to a price limit.", report);
        assertEquals(3, capture().lines().count());
        noHalts = true;
        assertEquals("This account gets nothing about halts from Alpaca.", new HaltCheck(access()).listen("iex", Duration.ofSeconds(30)));
    }

    @Test
    void aRefusedServiceIsReportedAndTheRestStillRuns() throws Exception {
        refuse = "NYSE_BOOK";
        String report = measure(Duration.ofMillis(500), true, false);
        assertTrue(report.contains("NYSE_BOOK SUBS failed: code 3, denied"), report);
        assertTrue(report.contains("| NASDAQ_BOOK | 4 |"), report);
    }

    @Test
    void aLostConnectionEndsTheRunAndMarksItIncomplete() throws Exception {
        dropAfterBooks = true;
        long begin = System.nanoTime();
        String report = measure(Duration.ofSeconds(20), true, false);
        assertTrue(System.nanoTime() - begin < 15_000_000_000L);
        assertTrue(report.contains("Schwab connection lost"), report);
        assertTrue(report.contains("Stopped early"), report);
    }

    @Test
    void wrongAlpacaKeysGiveAClearError() {
        secrets.write(AlpacaStream.SECRET, "WRONG");
        Exception e = assertThrows(IOException.class, () -> measure(Duration.ofSeconds(5), false, true));
        assertEquals("Alpaca login failed: code 402, auth failed", e.getMessage());
    }

    @Test
    void measuresTheTradesOfAllExchangesUnlessAskedOtherwise() throws Exception {
        assertEquals(0, new MeasureCli(access()).dispatch(new String[]{"run", "TEST", "--only", "alpaca", "--minutes", "0.01"}));
        String report = Files.readString(dir.resolve("docs/feed-measurements.md"));
        assertTrue(report.contains("| Alpaca sip trades | 1 |"), report);
    }

    @Test
    void previewChecksOrdersWithoutPlacingAny() throws Exception {
        try (FakeSchwab fake = new FakeSchwab()) {
            MeasureCli cli = new MeasureCli(Access.of(HttpClient.newHttpClient(), secrets, fake.uri(), alpaca.uri("/v2/"), http.uri(), http.uri(),
                    market.uri("/v1/stream"), http.uri(), http.uri(), http.uri(), dir));
            assertEquals(0, cli.dispatch(new String[]{"preview", "test", "99.90"}));
            assertEquals(10, fake.writes.size());
            assertTrue(fake.writes.stream().allMatch(w -> w.startsWith("POST /previewOrder ") && w.contains("\"quantity\":1,")));
        }
    }
}
