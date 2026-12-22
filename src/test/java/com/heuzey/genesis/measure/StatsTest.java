package com.heuzey.genesis.measure;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

class StatsTest {

    @Test
    void percentilesUseTheNearestRank() {
        Distribution d = new Distribution();
        for (int i = 2000; i >= 1; i--) {
            d.add(i);
        }
        assertEquals(1, d.percentile(0));
        assertEquals(1000, d.percentile(50));
        assertEquals(1980, d.percentile(99));
        assertEquals(2000, d.percentile(100));
    }

    @Test
    void theOpeningSnapshotCountsForGapsButNotRateOrDelay() {
        FeedStats s = new FeedStats("x", true);
        Instant t = Instant.parse("2026-01-05T15:00:00Z");
        s.record(new Arrival(0, t), t.minusSeconds(3600));
        s.record(new Arrival(250_000_000, t.plusMillis(250)), t.plusMillis(200));
        assertEquals(1, s.updates());
        assertEquals(250_000, s.gapMicros.percentile(100));
        assertEquals(50_000, s.delayMicros.percentile(100));
    }

    @Test
    void aSenderClockAheadOfOursGivesANegativeDelay() {
        FeedStats s = new FeedStats("x", false);
        Instant t = Instant.parse("2026-01-05T15:00:00Z");
        s.record(new Arrival(0, t), t.plusMillis(5));
        assertEquals(-5_000, s.delayMicros.percentile(50));
    }

    @Test
    void findsTheSameVenueAndPriceInBothBooks() {
        BookStats b = new BookStats();
        b.record("NYSE_BOOK", Json.MAPPER.readTree(
                "{\"2\":[{\"0\":10.50,\"1\":300,\"3\":[{\"0\":\"ARCX\",\"1\":300}]}],\"3\":[]}"));
        assertEquals(0, b.updatesWithBothBooks);
        b.record("NASDAQ_BOOK", Json.MAPPER.readTree(
                "{\"2\":[{\"0\":10.5,\"1\":350,\"3\":[{\"0\":\"ARCX\",\"1\":300},{\"0\":\"NSDQ\",\"1\":50}]}],\"3\":[]}"));
        assertEquals(1, b.updatesWithOverlap);
        assertEquals(1, b.updatesWithSameSizeOverlap);
        assertEquals("[ARCX]", b.sharedVenues.toString());
        assertFalse(b.bids.get("NASDAQ_BOOK").allMultiplesOf100);
        assertTrue(b.bids.get("NYSE_BOOK").allMultiplesOf100);
    }

    @Test
    void namesTheSessionFromThePlan() {
        assertEquals("closed", Report.sessionAt(LocalTime.of(6, 59)));
        assertEquals("pre-market", Report.sessionAt(LocalTime.of(7, 0)));
        assertEquals("session gap", Report.sessionAt(LocalTime.of(9, 25)));
        assertEquals("regular hours", Report.sessionAt(LocalTime.of(9, 30)));
        assertEquals("session gap", Report.sessionAt(LocalTime.of(16, 0)));
        assertEquals("after-hours", Report.sessionAt(LocalTime.of(16, 5)));
        assertEquals("closed", Report.sessionAt(LocalTime.of(20, 0)));
    }
}
