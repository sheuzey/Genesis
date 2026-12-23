package com.heuzey.genesis.schwab;

import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SchwabAuthTest {

    private final TestClock clock = new TestClock();
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> requests = new ArrayList<>();
    private int status = 200;
    private FakeHttp server;
    private SchwabAuth auth;

    @BeforeEach
    void start() throws Exception {
        server = new FakeHttp("/v1/oauth/token", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            FakeHttp.answer(x, status, "{\"access_token\":\"ACCESS" + requests.size() + "\",\"refresh_token\":\"REFRESH\",\"expires_in\":1800}");
        });
        secrets.write(SchwabAuth.APP_KEY, "KEY");
        secrets.write(SchwabAuth.APP_SECRET, "SECRET");
        auth = newAuth();
    }

    private SchwabAuth newAuth() {
        return new SchwabAuth(HttpClient.newHttpClient(),
                server.uri(), secrets, clock);
    }

    @AfterEach
    void stop() {
        server.close();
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
        assertThrows(IOException.class, () -> SchwabAuth.codeFrom("https://127.0.0.1:8182/?code=C0&state=other", "abc"));
        assertThrows(IOException.class, () -> SchwabAuth.codeFrom("https://127.0.0.1:8182/?code=C0", "abc"));
        assertThrows(IOException.class, () -> SchwabAuth.codeFrom("nonsense", "abc"));
    }

    @Test
    void neverPrintsTokens() throws Exception {
        String text = auth.exchange("code").toString();
        assertFalse(text.contains("ACCESS") || text.contains("REFRESH"));
    }
}
