package com.heuzey.genesis.schwab;

import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.connections.Connections.Light;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.massive.MassiveRest;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.SecretStore;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** The whole login and the Connections logic, against a pretend Schwab login service on this computer. */
class SchwabLoginTest {

    private final TestClock clock = new TestClock();
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> exchanged = new CopyOnWriteArrayList<>();
    private final List<URI> pages = new CopyOnWriteArrayList<>();
    private final AtomicInteger schwabReconnects = new AtomicInteger();
    private final AtomicInteger alpacaReconnects = new AtomicInteger();
    private final AtomicInteger secReconnects = new AtomicInteger();
    private final AtomicInteger massiveReconnects = new AtomicInteger();
    private final AtomicInteger marketNewsReconnects = new AtomicInteger();
    private volatile FeedEvent.State schwabState;
    private volatile FeedEvent.State alpacaState;
    private volatile FeedEvent.State secState;
    private volatile FeedEvent.State massiveState;
    private volatile FeedEvent.State marketNewsState;
    private volatile int status = 200;
    private int port;
    private FakeHttp server;
    private SchwabAuth auth;
    private SchwabLogin login;
    private Connections connections;

    @BeforeEach
    void start() throws Exception {
        server = new FakeHttp("/v1/oauth/token", x -> {
            exchanged.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            FakeHttp.answer(x, status, "{\"access_token\":\"A\",\"refresh_token\":\"R\",\"expires_in\":1800}");
        });
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        auth = new SchwabAuth(HttpClient.newHttpClient(), server.uri(), secrets, clock);
        login = new SchwabLogin(auth, port, pages::add);
    }

    @AfterEach
    void stop() {
        if (connections != null) {
            connections.close();
        }
        server.close();
    }

    private void storeKeys() {
        secrets.write(SchwabAuth.APP_KEY, "KEY");
        secrets.write(SchwabAuth.APP_SECRET, "SECRET");
    }

    private Connections connections() throws InterruptedException {
        connect(secrets);
        until("the first look", () -> connections.schwab().light() != Light.UNKNOWN && connections.alpaca().light() != Light.UNKNOWN);
        return connections;
    }

    private void connect(SecretStore store) {
        connections = new Connections(store, auth, login, new Connections.Provider(() -> schwabState, schwabReconnects::incrementAndGet),
                new Connections.Provider(() -> alpacaState, alpacaReconnects::incrementAndGet),
                new Connections.Provider(() -> marketNewsState, marketNewsReconnects::incrementAndGet),
                new Connections.Provider(() -> secState, secReconnects::incrementAndGet),
                new Connections.Provider(() -> massiveState, massiveReconnects::incrementAndGet), clock, ZoneOffset.UTC);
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

    /** Each look in the Keychain takes a moment, and the login comes after all keys. */
    @Test
    void doesNotAskForALoginBeforeItHasLookedForOne() throws Exception {
        storeKeys();
        auth.exchange("C");
        CountDownLatch slow = new CountDownLatch(1);
        connect(new SecretStore() {
            @Override
            public Optional<String> read(String name) throws IOException {
                try {
                    if (name.equals("alpaca-key-id") && !slow.await(20, TimeUnit.SECONDS)) {
                        throw new IOException("the test did not go on");
                    }
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return secrets.read(name);
            }

            @Override
            public void write(String name, String value) {
                secrets.write(name, value);
            }

            @Override
            public void delete(String name) {
                secrets.delete(name);
            }
        });
        until("the keys", connections::hasSchwabKeys);
        assertEquals(new Connections.Line(Light.UNKNOWN, "", "Checking"), connections.schwab());
        slow.countDown();
        until("the login", () -> connections.schwab().light() != Light.UNKNOWN);
        assertEquals(Light.GOOD, connections.schwab().light());
    }

    @Test
    void asksForALoginIfTheStoredOneCannotBeRead() throws Exception {
        storeKeys();
        secrets.write(SchwabAuth.TOKENS, "{");
        assertEquals("log in", connections().schwab().brief());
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
        server.also("/trader/v1/accounts/accountNumbers", x -> {
            int n = asked.incrementAndGet();
            FakeHttp.answer(x, 200, "[{\"accountNumber\":\"1000" + n + "\",\"hashValue\":\"HASH" + n + "\"}]");
        });
        storeKeys();
        auth.exchange("C");
        SchwabAccount account = new SchwabAccount(new SchwabRest(HttpClient.newHttpClient(),
                server.uri(), auth));
        assertEquals("HASH1", account.hash());
        assertEquals("HASH1", account.hash());
        account.forget();
        assertEquals("(account)", account.hide("HASH1"));
        assertEquals("HASH2", account.hash());
    }

    @Test
    void theContactForTheSecIsOptional() throws Exception {
        Connections c = connections();
        assertFalse(c.hasContact());
        assertEquals(Light.UNKNOWN, c.sec().light(), "nothing that has to be done");
        assertThrows(IOException.class, () -> c.saveContact("nobody"));
        assertThrows(IOException.class, () -> c.saveContact(""));
        assertThrows(IOException.class, () -> c.saveContact("a@example.com\nX: y"));
        assertEquals(0, secReconnects.get());
        c.saveContact(" someone@example.com ");
        until("asking the SEC", () -> secReconnects.get() == 1);
        assertEquals("someone@example.com", secrets.read(SecRest.CONTACT).orElseThrow());
        assertEquals(Light.GOOD, c.sec().light());
        secState = new FeedEvent.State(Status.FAILED, "The SEC refused the request", Instant.EPOCH);
        assertEquals(Light.ACTION, c.sec().light());
        assertEquals("The SEC refused the request", c.sec().full());
    }

    @Test
    void theKeyForPressReleasesIsOptional() throws Exception {
        Connections c = connections();
        assertFalse(c.hasMarketNewsKey());
        assertEquals(Light.UNKNOWN, c.marketNews().light(), "nothing that has to be done");
        c.saveMarketNewsKey(" mna-test-1 ");
        until("connecting with it", () -> marketNewsReconnects.get() == 1);
        assertEquals("mna-test-1", secrets.read(MarketNewsRest.KEY).orElseThrow());
        assertEquals(Light.GOOD, c.marketNews().light());
        marketNewsState = new FeedEvent.State(Status.RECONNECTING, "no answer", Instant.EPOCH);
        assertEquals(Light.BUSY, c.marketNews().light());
        assertEquals(0, secReconnects.get());
    }

    @Test
    void theKeyForTheFloatIsOptional() throws Exception {
        Connections c = connections();
        assertFalse(c.hasMassiveKey());
        assertEquals(Light.UNKNOWN, c.massive().light(), "nothing that has to be done");
        c.saveMassiveKey(" MASSIVEKEY ");
        until("asking with it", () -> massiveReconnects.get() == 1);
        assertEquals("MASSIVEKEY", secrets.read(MassiveRest.KEY).orElseThrow());
        assertEquals("Key stored", c.massive().full());
        massiveState = new FeedEvent.State(Status.FAILED, "Massive does not know this key", Instant.EPOCH);
        assertEquals(Light.ACTION, c.massive().light());
        assertEquals(0, marketNewsReconnects.get());
    }
}
