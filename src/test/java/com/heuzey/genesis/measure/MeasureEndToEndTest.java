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

/** Runs the tool against a fake Schwab. */
class MeasureEndToEndTest {

    @TempDir
    Path dir;
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> httpMethods = new CopyOnWriteArrayList<>();
    private final Set<String> services = ConcurrentHashMap.newKeySet();
    private FakeHttp http;
    private FakeWebSocketServer schwab;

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
                boolean ok = !service.equals("ADMIN") || r.path("parameters").path("Authorization").asString().equals("ACCESSTOKEN");
                services.add(service);
                c.send("{\"response\":[{\"service\":\"" + service + "\",\"requestid\":\"" + r.path("requestid").asString()
                        + "\",\"command\":\"" + r.path("command").asString() + "\",\"content\":{\"code\":" + (ok ? 0 : 3)
                        + ",\"msg\":\"" + (ok ? "ok" : "denied") + "\"}}]}");
                if (ok && service.equals("NEWS_HEADLINE")) {
                    String symbol = r.path("parameters").path("keys").asString();
                    for (String id : List.of("1", "2", "2")) {
                        c.send("{\"data\":[{\"service\":\"NEWS_HEADLINE\",\"content\":[{\"key\":\"" + symbol + "\",\"1\":176762346000" + id + ",\"2\":\"" + id
                                + "\",\"3\":\"A\",\"4\":\"Headline " + id + "\",\"9\":\"Wire\",\"10\":\"" + (id.equals("1") ? "" : "<p>Story</p>") + "\"}]}]}");
                    }
                }
            }
        });
        http = new FakeHttp("/", x -> {
            httpMethods.add(x.getRequestMethod());
            String body = !x.getRequestURI().getPath().equals("/trader/v1/userPreference") ? "[]" : "{\"streamerInfo\":[{\"streamerSocketUrl\":\"" + schwab.uri("/ws")
                        + "\",\"schwabClientCustomerId\":\"CUSTOMERID\",\"schwabClientCorrelId\":\"b\",\"schwabClientChannel\":\"c\",\"schwabClientFunctionId\":\"d\"}]}";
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
    }

    private Access access() {
        return Access.of(HttpClient.newHttpClient(), secrets, http.uri(), http.uri(), http.uri(), http.uri(), http.uri(), http.uri(), dir);
    }

    private String capture() throws Exception {
        try (var files = Files.list(dir.resolve("local/captures"))) {
            return Files.readString(files.findFirst().orElseThrow());
        }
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
        for (String secret : List.of("ACCESSTOKEN", "REFRESHTOKEN", "APPKEY", "APPSECRET", "ALPACAID", "ALPACASECRET", "CUSTOMERID")) {
            assertFalse(report.contains(secret) || capture.contains(secret), secret);
        }
    }

    @Test
    void previewChecksOrdersWithoutPlacingAny() throws Exception {
        try (FakeSchwab fake = new FakeSchwab()) {
            MeasureCli cli = new MeasureCli(Access.of(HttpClient.newHttpClient(), secrets, fake.uri(), http.uri(), http.uri(),
                    http.uri(), http.uri(), http.uri(), dir));
            assertEquals(0, cli.dispatch(new String[]{"preview", "brk.b", "99.90"}));
            assertEquals(10, fake.writes.size());
            assertTrue(fake.writes.stream().allMatch(w -> w.startsWith("POST /previewOrder ") && w.contains("\"quantity\":1,") && w.contains("BRK/B")));
        }
    }
}
