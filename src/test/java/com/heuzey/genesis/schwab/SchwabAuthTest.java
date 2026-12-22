package com.heuzey.genesis.schwab;

import com.heuzey.genesis.testing.MemorySecretStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SchwabAuthTest {

    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-01-05T14:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private final TestClock clock = new TestClock();
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> requests = new ArrayList<>();
    private int status = 200;
    private HttpServer server;
    private SchwabAuth auth;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/oauth/token", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"access_token\":\"ACCESS" + requests.size() + "\",\"refresh_token\":\"REFRESH\",\"expires_in\":1800}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        secrets.write(SchwabAuth.APP_KEY, "KEY");
        secrets.write(SchwabAuth.APP_SECRET, "SECRET");
        auth = newAuth();
    }

    private SchwabAuth newAuth() {
        return new SchwabAuth(HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), secrets, clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void exchangesTheCodeAndSurvivesARestart() throws Exception {
        auth.exchange("C0.abc@");
        assertTrue(requests.getFirst().contains("code=C0.abc%40"));
        assertTrue(requests.getFirst().contains("redirect_uri=https%3A%2F%2F127.0.0.1%3A8182"));
        assertEquals("ACCESS1", newAuth().accessToken());
        assertEquals(1, requests.size());
    }

    @Test
    void refreshesEarlyWithoutExtendingTheSevenDays() throws Exception {
        auth.exchange("code");
        Instant loginExpires = auth.current().loginExpires();
        clock.now = clock.now.plus(Duration.ofMinutes(24));
        assertEquals("ACCESS1", auth.accessToken());
        clock.now = clock.now.plus(Duration.ofMinutes(2));
        assertEquals("ACCESS2", auth.accessToken());
        assertEquals(loginExpires, auth.current().loginExpires());
    }

    @Test
    void asksForANewLoginAfterSevenDaysOrARejection() throws Exception {
        auth.exchange("code");
        clock.now = clock.now.plus(Duration.ofHours(1));
        status = 400;
        assertThrows(SchwabAuth.LoginRequired.class, auth::accessToken);
        status = 200;
        clock.now = clock.now.plus(Duration.ofDays(7));
        int before = requests.size();
        assertThrows(SchwabAuth.LoginRequired.class, auth::accessToken);
        assertEquals(before, requests.size());
    }

    @Test
    void readsTheCodeOnlyFromAnAnswerToThisLogin() throws Exception {
        assertEquals("C0.x@", SchwabAuth.codeFrom("https://127.0.0.1:8182/?code=C0.x%40&session=s&state=abc", "abc"));
        assertThrows(java.io.IOException.class, () -> SchwabAuth.codeFrom("https://127.0.0.1:8182/?code=C0&state=other", "abc"));
        assertThrows(java.io.IOException.class, () -> SchwabAuth.codeFrom("https://127.0.0.1:8182/?code=C0", "abc"));
        assertThrows(java.io.IOException.class, () -> SchwabAuth.codeFrom("nonsense", "abc"));
    }

    @Test
    void neverPrintsTokens() throws Exception {
        String text = auth.exchange("code").toString();
        assertFalse(text.contains("ACCESS") || text.contains("REFRESH"));
    }
}
