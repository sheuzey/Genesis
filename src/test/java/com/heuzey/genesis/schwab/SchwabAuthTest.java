package com.heuzey.genesis.schwab;

import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import com.heuzey.genesis.testing.Wait;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SchwabAuthTest {

    private final TestClock clock = new TestClock();
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    /** Makes the server wait until it is counted down, or null. */
    private volatile CountDownLatch hold;
    private FakeHttp server;
    private SchwabAuth auth;

    @BeforeEach
    void start() throws Exception {
        server = new FakeHttp("/v1/oauth/token", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            CountDownLatch wait = hold;
            if (wait != null) {
                await(wait);
            }
            FakeHttp.answer(x, status, "{\"access_token\":\"ACCESS" + requests.size() + "\",\"refresh_token\":\"REFRESH\",\"expires_in\":1800}");
        });
        secrets.write(SchwabAuth.APP_KEY, "KEY");
        secrets.write(SchwabAuth.APP_SECRET, "SECRET");
        auth = newAuth();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void later(Duration time) {
        clock.now = clock.now.plus(time);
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
        assertEquals(1, requests.size());
        later(Duration.ofMinutes(2));
        // The old one still works, and the next one comes in the background.
        assertEquals("ACCESS1", auth.accessToken());
        Wait.until("the new token", () -> token().equals("ACCESS2"));
        assertEquals(loginExpires, auth.current().loginExpires());
        assertEquals("ACCESS2", newAuth().accessToken());
        later(Duration.ofHours(1));
        assertEquals("ACCESS3", auth.accessToken());
        assertEquals(3, requests.size());
    }

    private String token() {
        try {
            return auth.accessToken();
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void anOrderNeitherWaitsForARenewalNorFailsWithIt() throws Exception {
        auth.exchange("code");
        later(Duration.ofMinutes(26));
        CountDownLatch slow = new CountDownLatch(1);
        hold = slow;
        assertEquals("ACCESS1", auth.accessToken());
        Wait.until("the request", () -> requests.size() == 2);
        assertEquals("ACCESS1", auth.accessToken());
        status = 503;
        hold = null;
        slow.countDown();
        Thread.sleep(100);
        assertEquals("ACCESS1", auth.accessToken());
        assertEquals(2, requests.size(), "it waits before it tries again");
        status = 200;
        later(Duration.ofSeconds(11));
        assertEquals("ACCESS1", auth.accessToken());
        Wait.until("the new token", () -> token().equals("ACCESS3"));
    }

    @Test
    void aTokenThatHasEndedIsRenewedOnceForAll() throws Exception {
        auth.exchange("code");
        later(Duration.ofHours(1));
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> all = threads.invokeAll(Collections.nCopies(20, auth::accessToken));
            for (Future<String> one : all) {
                assertEquals("ACCESS2", one.get());
            }
        }
        assertEquals(2, requests.size());
    }

    @Test
    void aRenewalDoesNotBringBackALoginThatWasDeleted() throws Exception {
        auth.exchange("code");
        later(Duration.ofMinutes(26));
        CountDownLatch slow = new CountDownLatch(1);
        hold = slow;
        auth.accessToken();
        Wait.until("the request", () -> requests.size() == 2);
        auth.logout();
        slow.countDown();
        Thread.sleep(150);
        assertThrows(SchwabAuth.LoginRequired.class, auth::accessToken);
        assertFalse(secrets.has(SchwabAuth.TOKENS));
    }

    @Test
    void aRefusedRenewalAsksForALoginWhileTheTokenStillWorks() throws Exception {
        auth.exchange("code");
        later(Duration.ofMinutes(26));
        status = 400;
        assertEquals("ACCESS1", auth.accessToken());
        Wait.until("the refusal", auth::isRefused);
        assertEquals("ACCESS1", auth.accessToken());
        assertTrue(auth.isRefused());
        // As with ./measure login, while Genesis is open.
        status = 200;
        newAuth().exchange("another");
        status = 400;
        later(Duration.ofSeconds(11));
        Wait.until("the new login", () -> token().equals("ACCESS3"));
        assertFalse(auth.isRefused());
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
