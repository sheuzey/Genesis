package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CandlesTest {

    /** Monday, 9:31:20 in New York. */
    private static final Instant NOW = Instant.parse("2026-01-05T14:31:20Z");
    private static final long MINUTE = Instant.parse("2026-01-05T14:31:00Z").getEpochSecond();
    private static final long FRIDAY = Instant.parse("2026-01-02T20:00:00Z").getEpochSecond();

    private final TestClock clock = new TestClock();
    private final List<Bar> minutes = new ArrayList<>();
    private final List<Bar> days = new ArrayList<>();
    private final List<String> reads = new ArrayList<>();
    private boolean broken;
    private final Candles candles = new Candles("TEST", new PriceHistory() {
        @Override
        public List<Bar> minutes(String symbol, int size, Instant from) throws IOException {
            reads.add(size + " from " + from);
            fail();
            return minutes.stream().filter(b -> b.time() >= from.getEpochSecond()).toList();
        }

        @Override
        public List<Bar> days(String symbol) throws IOException {
            reads.add("days");
            fail();
            return days;
        }

        private void fail() throws IOException {
            if (broken) {
                throw new IOException("Schwab answered HTTP 500 for the price history");
            }
        }
    }, clock, Runnable::run);

    @BeforeEach
    void start() {
        clock.now = NOW;
    }

    private static Bar bar(long time, long open, long high, long low, long close, long volume) {
        return Bar.of(time, open, high, low, close, volume);
    }

    private void state(Status status, String detail) {
        candles.onState(new FeedEvent.State(status, detail, NOW));
    }

    private void live(Timeframe... wanted) {
        state(Status.LIVE, "");
        candles.tick(List.of(wanted));
    }

    private void quote(long last, long volume) {
        candles.onTop(new Top("TEST", last - 1, last + 1, last, volume, new Arrival(0, clock.now)));
    }

    private Bar newest(Timeframe t) {
        return candles.today(t).getLast();
    }

    @Test
    void daysBeforeTodayAndTodayAreKeptApart() {
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        minutes.add(bar(MINUTE - 60, 20, 22, 19, 21, 200));
        assertEquals("Loading…", candles.message(Timeframe.M1));
        assertNull(candles.past(Timeframe.M1));
        live(Timeframe.M1, Timeframe.H1);
        assertEquals(List.of(minutes.getFirst()), candles.past(Timeframe.M1));
        assertEquals(List.of(minutes.getLast()), candles.today(Timeframe.M1));
        assertEquals(1, candles.past(Timeframe.H1).size());
        assertNull(candles.message(Timeframe.M1));
        // Nothing is read twice.
        int before = reads.size();
        candles.tick(List.of(Timeframe.M1, Timeframe.H1));
        assertEquals(before, reads.size());
    }

    @Test
    void tradesBuildTheNewestCandle() {
        live(Timeframe.M1);
        quote(100, 5_000);
        assertTrue(candles.today(Timeframe.M1).isEmpty(), "the first quote only says what traded before");
        quote(101, 5_300);
        quote(99, 5_400);
        // Only the bid or ask changed.
        quote(99, 5_400);
        quote(100, 5_500);
        assertEquals(new Bar(MINUTE, 101, 101, 99, 100, 500, 101 * 300 + 99 * 100 + 100 * 100), newest(Timeframe.M1));
        clock.now = NOW.plusSeconds(60);
        quote(103, 5_600);
        assertEquals(new Bar(MINUTE + 60, 103, 103, 103, 103, 100, 10_300), newest(Timeframe.M1));
        assertEquals(2, candles.today(Timeframe.M1).size());
        // The larger candle holds both.
        assertEquals(new Bar(MINUTE - 60, 101, 103, 99, 103, 600, 60_500), newest(Timeframe.M5));
    }

    @Test
    void theFinishedMinuteReplacesTheOneFromTheQuotes() {
        live(Timeframe.M1);
        quote(100, 5_000);
        quote(101, 5_300);
        Bar finished = bar(MINUTE, 100, 102, 98, 101, 900);
        candles.onMinute(finished);
        assertEquals(finished, newest(Timeframe.M1));
        // On connecting, the feed can repeat the last minute of the day before.
        candles.onMinute(bar(FRIDAY, 1, 1, 1, 1, 1));
        assertEquals(List.of(finished), candles.today(Timeframe.M1));
    }

    @Test
    void anUnfinishedMinuteFromTheHistoryDoesNotUndoLiveTrades() {
        live(Timeframe.M1);
        quote(100, 5_000);
        quote(101, 5_300);
        minutes.add(bar(MINUTE - 120, 90, 90, 90, 90, 50));
        minutes.add(bar(MINUTE, 101, 101, 101, 101, 10));
        state(Status.RECONNECTING, "lost");
        assertEquals("Reconnecting: lost", candles.message(Timeframe.M1));
        live(Timeframe.M1);
        assertEquals(50, candles.today(Timeframe.M1).getFirst().volume(), "the gap is filled");
        assertEquals(300, newest(Timeframe.M1).volume());
        // Minutes later that one is complete, so then the history knows best.
        minutes.set(1, bar(MINUTE, 101, 105, 100, 104, 250));
        clock.now = NOW.plusSeconds(301);
        candles.tick(List.of(Timeframe.M1));
        assertEquals(minutes.get(1), newest(Timeframe.M1));
    }

    @Test
    void theDailyCandleOfTodayHasRegularHoursOnly() {
        long friday = Instant.parse("2026-01-02T06:00:00Z").getEpochSecond();
        long today = Instant.parse("2026-01-05T06:00:00Z").getEpochSecond();
        days.add(bar(friday, 10, 12, 9, 11, 1_000));
        days.add(bar(today, 1, 1, 1, 1, 1));
        minutes.add(bar(MINUTE - 120, 50, 60, 40, 55, 7));
        minutes.add(bar(MINUTE - 60, 20, 22, 19, 21, 200));
        live(Timeframe.DAY);
        assertEquals(1, candles.past(Timeframe.DAY).size());
        assertEquals(Instant.parse("2026-01-02T05:00:00Z").getEpochSecond(), candles.past(Timeframe.DAY).getFirst().time());
        assertEquals(List.of(bar(Instant.parse("2026-01-05T05:00:00Z").getEpochSecond(), 20, 22, 19, 21, 200)), candles.today(Timeframe.DAY));
    }

    @Test
    void aFailureIsShownAndTriedAgain() {
        broken = true;
        live(Timeframe.M1);
        assertEquals("Schwab answered HTTP 500 for the price history", candles.message(Timeframe.M1));
        int before = reads.size();
        candles.tick(List.of(Timeframe.M1));
        assertEquals(before, reads.size(), "not at once");
        broken = false;
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        clock.now = NOW.plusSeconds(11);
        candles.tick(List.of(Timeframe.M1));
        assertNull(candles.message(Timeframe.M1));
        assertEquals(1, candles.past(Timeframe.M1).size());
    }

    @Test
    void withoutALoginItSaysSoAndReadsNothing() {
        state(Status.FAILED, "Log in to Schwab");
        candles.tick(List.of(Timeframe.M1));
        assertEquals("Log in to Schwab", candles.message(Timeframe.M1));
        assertTrue(reads.isEmpty());
    }

    @Test
    void anUnknownSymbolHasNoHistory() {
        live(Timeframe.M1);
        assertEquals("No price history for TEST", candles.message(Timeframe.M1));
    }

    @Test
    void aNewDayStartsOver() {
        minutes.add(bar(MINUTE - 60, 20, 22, 19, 21, 200));
        live(Timeframe.M1);
        assertEquals(0, candles.past(Timeframe.M1).size());
        clock.now = Instant.parse("2026-01-06T09:00:00Z");
        candles.tick(List.of(Timeframe.M1));
        assertEquals(1, candles.past(Timeframe.M1).size());
        assertTrue(candles.today(Timeframe.M1).isEmpty());
    }
}
