package com.heuzey.genesis.massive;

import com.heuzey.genesis.facts.Shares;
import com.heuzey.genesis.facts.Shorts;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.secrets.SecretStore;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Floats and short interest from a fake Massive. The shape of the answers is from its documentation. */
class MassiveRestTest {

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final TestClock clock = new TestClock();
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    /** Of all rows, in place of their dates. Or null. */
    private volatile String date;
    private FakeHttp http;
    private MassiveRest rest;

    @BeforeEach
    void start() throws Exception {
        http = new FakeHttp("/", x -> {
            String query = x.getRequestURI().getQuery();
            queries.add(x.getRequestURI().getPath() + "?" + query);
            keys.add(x.getRequestHeaders().getFirst("Authorization"));
            String answer = x.getRequestURI().getPath().endsWith("float") ? floats(query) : """
                    {"status":"OK","results":[{"ticker":"UP","short_interest":900,"settlement_date":"2025-12-15","days_to_cover":1.25},
                     {"ticker":"BRK.B","short_interest":70,"settlement_date":"2025-12-15"},{"ticker":"UP","short_interest":100,"settlement_date":"2025-11-28","days_to_cover":1},
                     {"ticker":"BAD","short_interest":5,"settlement_date":""},{"ticker":"NONE","short_interest":5}]}""";
            FakeHttp.answer(x, status, status != 200 ? "{\"status\":\"ERROR\"}" : date == null ? answer : answer.replaceAll("_date\":\"[^\"]*", "_date\":\"" + date));
        });
        rest = new MassiveRest(HttpClient.newHttpClient(), http.uri(), secrets, clock);
    }

    /** The next page is on another server, which must not get the key. */
    private static String floats(String query) {
        return query.contains("cursor=abc") ? "{\"results\":[{\"ticker\":\"BRK.B\",\"free_float\":1300000000,\"effective_date\":\"2025-12-20\"},{\"ticker\":\"ZERO\",\"effective_date\":\"2025-12-20\"},"
                + "{\"ticker\":\"BAD\",\"free_float\":7,\"effective_date\":\"\"},{\"ticker\":\"NONE\",\"free_float\":7}]}"
                : "{\"results\":[{\"ticker\":\"UP\",\"free_float\":4200000,\"free_float_percent\":61.5,\"effective_date\":\"2025-12-20\"}],\"next_url\":\"https://elsewhere.example/stocks/vX/float?cursor=abc%3D\"}";
    }

    @AfterEach
    void stop() {
        http.close();
    }

    @Test
    void readsAllStocksOnceADay() throws Exception {
        secrets.write(MassiveRest.KEY, "MASSIVEKEY");
        LocalDate asOf = LocalDate.of(2025, 12, 20);
        assertEquals(Map.of("UP", new Shares(4_200_000, asOf), "BRK/B", new Shares(1_300_000_000, asOf)), rest.floats());
        LocalDate settled = LocalDate.of(2025, 12, 15);
        assertEquals(Map.of("UP", new Shorts(900, settled, new BigDecimal("1.25")), "BRK/B", new Shorts(70, settled, null)), rest.shorts(), "the newest report of each");
        rest.floats();
        rest.shorts();
        assertEquals(3, queries.size(), queries.toString());
        assertEquals(List.of("Bearer MASSIVEKEY", "Bearer MASSIVEKEY", "Bearer MASSIVEKEY"), keys);
        assertTrue(queries.stream().noneMatch(q -> q.contains("MASSIVEKEY")));
        assertEquals(Status.LIVE, rest.state().status());
        clock.now = clock.now.plus(Duration.ofDays(1));
        rest.floats();
        assertEquals(5, queries.size());
    }

    @Test
    void anAnswerWithoutASingleDateIsAFailure() throws Exception {
        secrets.write(MassiveRest.KEY, "MASSIVEKEY");
        date = "soon";
        assertEquals("Massive's answer could not be read", assertThrows(IOException.class, () -> rest.shorts()).getMessage());
        assertEquals(Status.RECONNECTING, rest.state().status());
        assertThrows(IOException.class, () -> rest.shorts());
        assertThrows(IOException.class, () -> rest.floats());
        assertEquals(1, queries.size(), "it waits before it asks again");
        date = null;
        rest.forget();
        assertEquals(2, rest.floats().size());
    }

    @Test
    void withoutAKeyItAsksNothing() {
        assertThrows(SecretStore.Missing.class, () -> rest.floats());
        assertEquals(List.of(), queries);
        assertNull(rest.state());
    }

    @Test
    void afterARefusalItWaits() throws Exception {
        secrets.write(MassiveRest.KEY, "WRONG");
        status = 401;
        assertEquals("Massive does not know this key", assertThrows(IOException.class, () -> rest.floats()).getMessage());
        assertEquals(Status.FAILED, rest.state().status());
        status = 200;
        assertThrows(IOException.class, () -> rest.shorts());
        assertEquals(1, queries.size());
        secrets.write(MassiveRest.KEY, "MASSIVEKEY");
        rest.forget();
        assertEquals(2, rest.floats().size());
        assertEquals("Bearer MASSIVEKEY", keys.getLast());
    }
}
