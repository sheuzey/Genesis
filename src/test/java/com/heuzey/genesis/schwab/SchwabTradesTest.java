package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.BookedTrades;
import com.heuzey.genesis.feed.BookedTrades.Trade;
import com.heuzey.genesis.testing.FakeSchwab;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The list of trades from a pretend Schwab on this computer. */
class SchwabTradesTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 1, 5);

    private FakeSchwab schwab;
    private SchwabAccountFeed account;

    @BeforeEach
    void start() throws Exception {
        schwab = new FakeSchwab();
        MemorySecretStore secrets = new MemorySecretStore();
        secrets.logInToSchwab("SECRETTOKEN");
        HttpClient client = HttpClient.newHttpClient();
        SchwabRest rest = new SchwabRest(client, schwab.uri(), new SchwabAuth(client, schwab.uri(), secrets, Clock.systemUTC()));
        account = new SchwabAccountFeed(rest, new SchwabAccount(rest), Duration.ofMinutes(5), 5);
        schwab.mostTrades = 5;
    }

    @AfterEach
    void stop() {
        account.close();
        schwab.close();
    }

    private static List<Integer> shares(BookedTrades b) {
        return b.trades().stream().map(t -> t.shares().intValueExact()).toList();
    }

    @Test
    void readsEveryFillWithItsFees() throws Exception {
        // One order that filled in two parts within a second, a short sale, and a sale after hours.
        schwab.book(11, "2026-01-05T14:30:01+0000", "TEST", 60, "10.05", "OPENING", "0.0", "0.0");
        schwab.book(12, "2026-01-05T14:30:01+0000", "TEST", 40, "10.0512", "OPENING", "-1.5", "0.0");
        schwab.book(14, "2026-01-05T23:10:00+0000", "TEST", -100, "10.2", "CLOSING", "0.0", "-0.03");
        schwab.book(13, "2026-01-05T15:00:00+0000", "OTHER", -10, "50", "OPENING", "0.0", "-0.01");
        BookedTrades b = account.booked(MONDAY, MONDAY);
        assertEquals(0, b.leftOut());
        assertEquals(List.of(60, 40, -10, -100), shares(b));
        Trade second = b.trades().get(1);
        assertEquals("TEST", second.symbol());
        assertEquals("2026-01-05T14:30:01Z", second.at().toString());
        assertEquals(new BigDecimal("10.0512"), second.price());
        assertEquals(0, second.commission().compareTo(new BigDecimal("-1.5")));
        assertEquals(List.of(true, true, true, false), b.trades().stream().map(Trade::opens).toList());
        assertEquals(0, b.trades().getLast().fees().compareTo(new BigDecimal("-0.03")));
        assertEquals(1, schwab.tradeReads.size());
        assertEquals(List.of(), schwab.writes);
    }

    @Test
    void takesOnlyTheseDaysInNewYork() throws Exception {
        schwab.book(1, "2026-01-05T04:59:59+0000", "TEST", 1, "10", "OPENING", "0", "0");
        schwab.book(2, "2026-01-05T05:00:00+0000", "TEST", 2, "10", "OPENING", "0", "0");
        schwab.book(3, "2026-01-06T04:59:59+0000", "TEST", 3, "10", "OPENING", "0", "0");
        schwab.book(4, "2026-01-06T05:00:00+0000", "TEST", 4, "10", "OPENING", "0", "0");
        assertEquals(List.of(2, 3), shares(account.booked(MONDAY, MONDAY)));
        assertEquals(List.of(), shares(account.booked(MONDAY.minusDays(9), MONDAY.minusDays(5))));
    }

    @Test
    void asksAgainForLessWhenAnAnswerIsFull() throws Exception {
        for (int i = 1; i <= 9; i++) {
            schwab.book(i, "2026-01-05T15:0" + i + ":00+0000", "TEST", i, "10", "OPENING", "0", "0");
        }
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9), shares(account.booked(MONDAY, MONDAY)));
        assertTrue(schwab.tradeReads.size() > 3);
    }

    @Test
    void asksForManyDaysInParts() throws Exception {
        schwab.book(1, "2025-11-03T15:00:00+0000", "TEST", 1, "10", "OPENING", "0", "0");
        schwab.book(2, "2026-01-05T15:00:00+0000", "TEST", -1, "10", "CLOSING", "0", "0");
        assertEquals(List.of(1, -1), shares(account.booked(LocalDate.of(2025, 11, 3), MONDAY)));
        assertEquals(3, schwab.tradeReads.size());
    }

    @Test
    void countsWhatItLeavesOut() throws Exception {
        schwab.book("{\"activityId\":1,\"time\":\"2026-01-05T15:00:00+0000\",\"status\":\"VALID\",\"transferItems\":[{\"instrument\":{\"assetType\":\"OPTION\","
                + "\"symbol\":\"TEST  260116C00010000\"},\"amount\":1,\"price\":2,\"positionEffect\":\"OPENING\"}]}");
        schwab.book("{\"activityId\":2,\"time\":\"2026-01-05T15:00:00+0000\",\"status\":\"INVALID\",\"transferItems\":[{\"instrument\":{\"assetType\":\"EQUITY\","
                + "\"symbol\":\"TEST\"},\"amount\":1,\"price\":2,\"positionEffect\":\"OPENING\"}]}");
        schwab.book("{\"activityId\":3,\"time\":\"2026-01-05T15:00:00+0000\",\"status\":\"VALID\",\"transferItems\":[{\"instrument\":{\"assetType\":"
                + "\"COLLECTIVE_INVESTMENT\",\"symbol\":\"FUND\"},\"amount\":1,\"price\":2}]}");
        BookedTrades b = account.booked(MONDAY, MONDAY);
        assertEquals(2, b.leftOut());
        assertEquals("FUND", b.trades().getFirst().symbol());
        assertTrue(b.trades().getFirst().fund());
        assertNull(b.trades().getFirst().opens());
    }

    @Test
    void anErrorDoesNotShowTheAccount() {
        schwab.failTrades = true;
        IOException e = assertThrows(IOException.class, () -> account.booked(MONDAY, MONDAY));
        assertEquals("Schwab answered HTTP 500 for the trades", e.getMessage());
    }
}
