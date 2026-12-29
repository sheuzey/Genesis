package com.heuzey.genesis.databento;

import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class HistoryCheckTest {

    /** 1:47 PM in New York. */
    private static final Instant START = Instant.parse("2026-12-28T18:47:00Z");
    private static final int REGULAR = 1;

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final Map<String, byte[]> data = new ConcurrentHashMap<>();
    private volatile String refusal;
    /** Times with this in them cost nothing. */
    private volatile String closed = "none";
    private FakeHttp http;
    private HistoryCheck check;
    @TempDir
    private Path folder;

    @BeforeEach
    void start() throws Exception {
        secrets.write(DatabentoStream.KEY, FakeDatabento.KEY);
        http = new FakeHttp("/v0/metadata.get_cost", x -> {
            requests.add("COST " + x.getRequestURI().getQuery());
            if (refusal != null) {
                FakeHttp.answer(x, 401, refusal);
            } else {
                FakeHttp.answer(x, x.getRequestHeaders().getFirst("Authorization").equals("Basic "
                        + Base64.getEncoder().encodeToString((FakeDatabento.KEY + ":").getBytes(StandardCharsets.UTF_8))) ? 200 : 400,
                        x.getRequestURI().getQuery().contains(closed) ? "0.0" : "0.0125");
            }
        });
        http.also("/v0/timeseries.get_range", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(x.getRequestMethod() + " " + body);
            String schema = body.replaceAll(".*schema=([^&]*).*", "$1");
            byte[] records = Dbn.all(Dbn.header(), data.getOrDefault(schema, new byte[0]));
            x.sendResponseHeaders(200, records.length);
            x.getResponseBody().write(records);
            x.close();
        });
        check = new HistoryCheck(new DatabentoRest(HttpClient.newHttpClient(), http.uri(), secrets), "BRK/B", START);
    }

    @AfterEach
    void stop() {
        http.close();
    }

    @Test
    void asksWhatItCostsWithoutDownloading() throws Exception {
        assertEquals("BRK/B, one minute from Mon Dec 28, 1:47 PM in New York", check.title());
        assertEquals(new BigDecimal("0.0750"), check.cost());
        assertEquals(6, requests.size());
        assertTrue(requests.stream().allMatch(r -> r.startsWith("COST dataset=EQUS.SIP&schema=") && r.contains("&symbols=BRK.B&")));
        assertTrue(requests.getFirst().endsWith("&start=1798483620000000000&end=1798483680000000000"), requests.getFirst());
    }

    @Test
    void comparesTheExchangesWithTheBestQuote() throws Exception {
        // NYSE does not change during the minute. ARCA is 6 seconds late with a better bid.
        data.put("bbo-1m", Dbn.quote(DbnRecord.VENUE_MINUTE, Dbn.NYSE, START.minusSeconds(60), "10.00", 100, "10.02", 100, REGULAR));
        data.put("cmbp-1", Dbn.all(Dbn.quote(DbnRecord.MARKET_QUOTE, Dbn.MARKET, START, "10.00", 100, "10.02", 100, 0),
                Dbn.quote(DbnRecord.MARKET_QUOTE, Dbn.MARKET, START.plusSeconds(20), "10.01", 200, "10.02", 100, 0)));
        data.put("mbp-1", Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.ARCA, START.plusSeconds(26), "10.01", 200, "10.05", 100, REGULAR));
        data.put("trades", Dbn.all(Dbn.trade(Dbn.NYSE, START.plusSeconds(1), "10.02", 100, REGULAR), Dbn.trade(131, START.plusSeconds(2), "10.01", 0, REGULAR, 0, 0, 12),
                Dbn.trade(131, START.plusSeconds(60).minusNanos(1), "10.01", 50, REGULAR, 0, 0, 12)));
        data.put("status", Dbn.all(Dbn.status(Dbn.MARKET, START.minus(Duration.ofHours(3)), 9, 50), Dbn.status(Dbn.NASDAQ, START.minus(Duration.ofHours(2)), 8, 60)));
        data.put("statistics", Dbn.statistic(START.minus(Duration.ofHours(3)), 25, "11.55"));
        String report = check.run(folder.resolve("DATABENTO"));
        assertTrue(report.contains("2 with 150 shares, 1 of them set the last price"), report);
        assertTrue(report.contains("1 trades, which Genesis leaves out"), report);
        assertTrue(report.contains("1 changes from 2 exchanges: ARCX XNYS"), report);
        assertTrue(report.contains("bid 90.0% and ask 100.0% of the time"), report);
        assertTrue(report.contains("10:47:00.000  UTP  action 9") || report.contains("10:47:00.000  CTA  action 9"), report);
        assertTrue(report.contains("11:47:00.000  XNAS  action 8  reason 60"), report);
        assertTrue(report.contains("highest 11.55"), report);
        assertEquals(6, requests.size());
        assertTrue(requests.stream().allMatch(r -> r.startsWith("POST ") && r.endsWith("&encoding=dbn&compression=none")));
        try (var files = Files.list(folder)) {
            assertEquals(6, files.count());
        }
    }

    @Test
    void aMinuteWithoutTradesIsNoError() throws Exception {
        assertTrue(check.run(folder.resolve("DATABENTO")).contains("not known, no quotes"));
    }

    @Test
    void aRefusalIsShownWithoutTheKey() {
        refusal = "{\"detail\":{\"case\":\"auth_authentication_failed\",\"message\":\"Authentication failed.\",\"status_code\":401}}";
        IOException e = assertThrows(IOException.class, check::cost);
        assertEquals("Databento answered HTTP 401 for the cost: Authentication failed.", e.getMessage());
        assertTrue(ServiceException.isPermanent(e));
    }

    @Test
    void withoutATimeItSkipsHolidays() throws Exception {
        DatabentoRest rest = new DatabentoRest(HttpClient.newHttpClient(), http.uri(), secrets);
        // On Monday evening the newest weekday that is old enough is Christmas.
        closed = "start=" + Instant.parse("2026-12-25T15:00:00Z").getEpochSecond();
        assertEquals(Instant.parse("2026-12-24T15:00:00Z"), HistoryCheck.newest(rest, "SPY", Instant.parse("2026-12-29T01:00:00Z")).start());
        closed = "none";
        assertEquals(Instant.parse("2026-12-25T15:00:00Z"), HistoryCheck.newest(rest, "SPY", Instant.parse("2026-12-29T01:00:00Z")).start());
        closed = "start=";
        assertEquals(0, HistoryCheck.newest(rest, "NONE", Instant.parse("2026-12-29T01:00:00Z")).cost().signum(), "it gives up after a few days");
    }

    @Test
    void theUsualMinuteIsOnAWeekdayAndADayOld() {
        // Tuesday evening, Tuesday morning, and a Monday.
        assertEquals(Instant.parse("2026-12-28T15:00:00Z"), HistoryCheck.usual(Instant.parse("2026-12-29T22:00:00Z")));
        assertEquals(Instant.parse("2026-12-25T15:00:00Z"), HistoryCheck.usual(Instant.parse("2026-12-29T14:00:00Z")));
        assertEquals(Instant.parse("2026-12-25T15:00:00Z"), HistoryCheck.usual(Instant.parse("2026-12-28T20:00:00Z")));
    }
}
