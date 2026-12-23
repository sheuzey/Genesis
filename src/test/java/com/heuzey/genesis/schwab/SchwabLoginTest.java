package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.login.Connections;
import com.heuzey.genesis.login.Connections.Light;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** The whole login and the Connections logic, against a pretend Schwab login service on this computer. */
class SchwabLoginTest {

    private static final class TestClock extends Clock {
        volatile Instant now = Instant.parse("2026-01-05T14:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private final TestClock clock = new TestClock();
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> exchanged = new CopyOnWriteArrayList<>();
    private final List<URI> pages = new CopyOnWriteArrayList<>();
    private final AtomicInteger schwabReconnects = new AtomicInteger();
    private final AtomicInteger alpacaReconnects = new AtomicInteger();
    private volatile FeedEvent.State schwabState;
    private volatile FeedEvent.State alpacaState;
    private volatile int status = 200;
    private int port;
    private HttpServer server;
    private SchwabAuth auth;
    private SchwabLogin login;
    private Connections connections;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/oauth/token", x -> {
            exchanged.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"access_token\":\"A\",\"refresh_token\":\"R\",\"expires_in\":1800}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        auth = new SchwabAuth(HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort()), secrets, clock);
        login = new SchwabLogin(auth, port, pages::add);
    }

    @AfterEach
    void stop() {
        if (connections != null) {
            connections.close();
        }
        server.stop(0);
    }

    private void storeKeys() {
        secrets.write(SchwabAuth.APP_KEY, "KEY");
        secrets.write(SchwabAuth.APP_SECRET, "SECRET");
    }

    private Connections connections() throws InterruptedException {
        connections = new Connections(secrets, auth, login, new Connections.Provider(() -> schwabState, schwabReconnects::incrementAndGet),
                new Connections.Provider(() -> alpacaState, alpacaReconnects::incrementAndGet), clock, ZoneOffset.UTC);
        until("the first look", () -> connections.schwab().light() != Light.UNKNOWN && connections.alpaca().light() != Light.UNKNOWN);
        return connections;
    }

    private static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "timed out waiting for " + what);
            Thread.sleep(5);
        }
    }

    private interface Step {
        void run() throws Exception;
    }

    private static CompletableFuture<Void> inBackground(Step step) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                step.run();
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        });
        return done;
    }

    private static Throwable failure(CompletableFuture<Void> f) {
        try {
            f.get(20, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (CancellationException e) {
            return e;
        } catch (Exception e) {
            return new AssertionError("no answer", e);
        }
    }

    private String state(int page) {
        String query = pages.get(page).getRawQuery();
        return query.substring(query.indexOf("&state=") + 7);
    }

    @Test
    void theBrowserAnswerLogsInAndReconnectsTheLadders() throws Exception {
        storeKeys();
        Connections c = connections();
        assertEquals("log in", c.schwab().brief());
        CompletableFuture<Void> done = inBackground(c::logIn);
        until("the browser", () -> !pages.isEmpty());
        assertTrue(pages.getFirst().toString().contains("client_id=KEY"));
        assertFalse(pages.getFirst().toString().contains("SECRET"));
        CallbackServerTest.get(port, "/?code=forged&state=wrong");
        assertFalse(done.isDone());
        CallbackServerTest.get(port, "/?code=REAL&session=1&state=" + state(0));
        assertNull(failure(done));
        assertTrue(exchanged.getFirst().contains("code=REAL"));
        until("the new state", () -> c.schwab().light() == Light.GOOD);
        assertEquals("Logged in. The login ends on Mon, Jan 12 at 2:00 PM", c.schwab().full());
        until("the reconnect", () -> schwabReconnects.get() == 1);
    }

    @Test
    void aPastedAddressWorksWhenTheBrowserCannotAnswer() throws Exception {
        storeKeys();
        // Something else has the port, so only pasting is left.
        try (ServerSocket taken = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            assertTrue(taken.isBound());
            assertThrows(IOException.class, () -> login.paste("https://127.0.0.1:8182/?code=X"));
            CompletableFuture<Void> done = inBackground(login::login);
            until("the browser", () -> !pages.isEmpty());
            assertEquals("That address has no login code in it",
                    assertThrows(IOException.class, () -> login.paste("https://127.0.0.1:8182/")).getMessage());
            assertThrows(IOException.class, () -> login.paste("https://127.0.0.1:8182/?code=X&state=other"));
            assertFalse(done.isDone());
            login.paste("  https://127.0.0.1:8182/?code=PASTED&session=2&state=" + state(0) + "\n");
            assertNull(failure(done));
        }
        assertTrue(exchanged.getFirst().contains("code=PASTED"));
    }

    @Test
    void cancellingAndStartingAgainFreesThePort() throws Exception {
        storeKeys();
        CompletableFuture<Void> first = inBackground(login::login);
        until("the browser", () -> pages.size() == 1);
        login.cancel();
        assertInstanceOf(CancellationException.class, failure(first));
        CompletableFuture<Void> second = inBackground(login::login);
        until("the browser again", () -> pages.size() == 2);
        CallbackServerTest.get(port, "/?code=C&state=" + state(1));
        assertNull(failure(second));
        assertEquals(1, exchanged.size());
    }

    @Test
    void aRefusedLoginSaysSo() throws Exception {
        storeKeys();
        status = 401;
        CompletableFuture<Void> done = inBackground(login::login);
        until("the browser", () -> !pages.isEmpty());
        login.paste("https://127.0.0.1:8182/?code=C&state=" + state(0));
        assertTrue(failure(done).getMessage().startsWith("Schwab rejected the login (HTTP 401)"));
        assertTrue(secrets.read(SchwabAuth.TOKENS).isEmpty());
    }

    @Test
    void remindsADayBeforeTheLoginEnds() throws Exception {
        storeKeys();
        auth.exchange("C");
        Connections c = connections();
        assertEquals(Light.GOOD, c.schwab().light());
        clock.now = clock.now.plus(Duration.ofDays(6)).minusSeconds(1);
        assertEquals(Light.GOOD, c.schwab().light());
        clock.now = clock.now.plusSeconds(2);
        assertEquals("ends 2:00 PM", c.schwab().brief());
        assertEquals(Light.ACTION, c.schwab().light());
        clock.now = clock.now.plus(Duration.ofDays(1));
        assertEquals("log in", c.schwab().brief());
        // A login that was there at the start is no reason to reconnect.
        assertEquals(0, schwabReconnects.get());
    }

    @Test
    void showsHowTheConnectionsAreDoing() throws Exception {
        storeKeys();
        auth.exchange("C");
        Connections c = connections();
        schwabState = new FeedEvent.State(Status.LIVE, "", Instant.EPOCH);
        assertTrue(c.schwab().full().startsWith("Connected."));
        schwabState = new FeedEvent.State(Status.RECONNECTING, "no answer from the server", Instant.EPOCH);
        assertEquals(Light.BUSY, c.schwab().light());
        schwabState = new FeedEvent.State(Status.FAILED, "Schwab rejected the login", Instant.EPOCH);
        assertEquals("log in", c.schwab().brief());
    }

    @Test
    void newKeysAreCheckedAndEndAnOldLogin() throws Exception {
        Connections c = connections();
        assertEquals("add keys", c.schwab().brief());
        assertEquals("add keys", c.alpaca().brief());
        c.saveAlpacaKeys(" ID ", "ALPACA\n");
        until("the Alpaca check", () -> alpacaReconnects.get() == 1);
        assertEquals("ID", secrets.read("alpaca-key-id").orElseThrow());
        alpacaState = new FeedEvent.State(Status.FAILED, "Alpaca login failed: code 402, auth failed", Instant.EPOCH);
        assertEquals("check keys", c.alpaca().brief());

        c.saveSchwabKeys("KEY", "SECRET");
        until("the keys", () -> c.schwab().brief().equals("log in"));
        auth.exchange("C");
        c.saveSchwabKeys("", "SECRET");
        assertTrue(secrets.read(SchwabAuth.TOKENS).isPresent());
        c.saveSchwabKeys("OTHER", "");
        assertTrue(secrets.read(SchwabAuth.TOKENS).isEmpty());
        assertEquals("SECRET", secrets.read(SchwabAuth.APP_SECRET).orElseThrow());
        assertThrows(IOException.class, () -> c.saveSchwabKeys("two words", ""));
        assertEquals("OTHER", secrets.read(SchwabAuth.APP_KEY).orElseThrow());
    }

    @Test
    void saysWhenSchwabEndsTheLoginEarly() throws Exception {
        storeKeys();
        auth.exchange("C");
        Connections c = connections();
        schwabState = new FeedEvent.State(Status.LIVE, "", Instant.EPOCH);
        clock.now = clock.now.plus(Duration.ofHours(1));
        status = 400;
        assertThrows(SchwabAuth.LoginRequired.class, auth::accessToken);
        // The price stream can outlive the login, so it alone must not keep the light green.
        assertEquals("log in", c.schwab().brief());
        status = 200;
        auth.exchange("D");
        assertEquals(Light.GOOD, c.schwab().light());
    }

    @Test
    void aNewLoginAsksForTheAccountAgainButStillHidesTheOldOne() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        server.createContext("/trader/v1/accounts/accountNumbers", x -> {
            int n = asked.incrementAndGet();
            byte[] body = ("[{\"accountNumber\":\"1000" + n + "\",\"hashValue\":\"HASH" + n + "\"}]").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        storeKeys();
        auth.exchange("C");
        SchwabAccount account = new SchwabAccount(new SchwabRest(HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), auth));
        assertEquals("HASH1", account.hash());
        assertEquals("HASH1", account.hash());
        account.forget();
        assertEquals("(account)", account.hide("HASH1"));
        assertEquals("HASH2", account.hash());
    }
}
