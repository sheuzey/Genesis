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
    /** The source for older ones, which gives two at a time. */
    private final List<Bar> older = new ArrayList<>();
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

        @Override
        public Older older() {
            return (symbol, size, before) -> {
                reads.add(size + " before " + before);
                fail();
                List<Bar> known = older.stream().filter(b -> b.time() < before.getEpochSecond()).toList();
                return known.subList(Math.max(0, known.size() - 2), known.size());
            };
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
    void olderCandlesComeOnRequestUntilTheBeginning() {
        long hour = Instant.parse("2020-03-02T15:00:00Z").getEpochSecond();
        for (int i = 0; i < 3; i++) {
            older.add(bar(hour + i * 3600, 10 + i, 20, 5, 11 + i, 100));
        }
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        candles.wantOlder(Timeframe.H1);
        live(Timeframe.H1);
        candles.tick(List.of(Timeframe.H1));
        assertEquals(1, candles.past(Timeframe.H1).size(), "nobody asked while there was nothing to see");
        candles.wantOlder(Timeframe.H1);
        assertEquals("Loading older prices…", candles.olderMessage(Timeframe.H1));
        candles.tick(List.of(Timeframe.H1));
        assertNull(candles.olderMessage(Timeframe.H1));
        assertEquals("60 before 2026-01-02T20:00:00Z", reads.getLast());
        assertEquals(List.of(hour + 3600, hour + 7200, FRIDAY), candles.past(Timeframe.H1).stream().map(Bar::time).toList());
        candles.tick(List.of(Timeframe.H1));
        assertEquals("60 before 2026-01-02T20:00:00Z", reads.getLast(), "one request brings one piece");
        for (int i = 0; i < 3; i++) {
            candles.wantOlder(Timeframe.H1);
            candles.tick(List.of(Timeframe.H1));
        }
        assertEquals(older.getFirst(), candles.past(Timeframe.H1).getFirst());
        assertEquals(1, reads.stream().filter(r -> r.equals("60 before 2020-03-02T15:00:00Z")).count(), "the beginning is asked for once");
        assertNull(candles.olderMessage(Timeframe.H1));
    }

    @Test
    void olderCandlesOfAQuietStockBeginBeforeTheFirstDays() {
        live(Timeframe.M5);
        candles.wantOlder(Timeframe.M5);
        candles.tick(List.of(Timeframe.M5));
        assertEquals("5 before 2025-12-16T05:00:00Z", reads.getLast());
        // All days come at once, so there is nothing to ask for.
        days.add(bar(FRIDAY, 10, 12, 9, 11, 1_000));
        candles.tick(List.of(Timeframe.DAY));
        int before = reads.size();
        candles.wantOlder(Timeframe.DAY);
        candles.tick(List.of(Timeframe.DAY));
        assertEquals(before, reads.size());
    }

    @Test
    void withoutOlderCandlesTheOthersStay() {
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        live(Timeframe.M1);
        broken = true;
        candles.wantOlder(Timeframe.M1);
        candles.tick(List.of(Timeframe.M1));
        assertEquals("No older prices yet: Schwab answered HTTP 500 for the price history", candles.olderMessage(Timeframe.M1));
        assertNull(candles.message(Timeframe.M1));
        assertEquals(1, candles.past(Timeframe.M1).size());
        int before = reads.size();
        candles.tick(List.of(Timeframe.M1));
        assertEquals(before, reads.size(), "not at once");
        broken = false;
        older.add(bar(FRIDAY - 60, 10, 12, 9, 11, 100));
        clock.now = NOW.plusSeconds(11);
        candles.tick(List.of(Timeframe.M1));
        assertEquals(2, candles.past(Timeframe.M1).size());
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
