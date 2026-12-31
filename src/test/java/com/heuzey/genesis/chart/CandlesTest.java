package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.CheckedPrices;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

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
    private final PriceHistory history = new PriceHistory() {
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
    };
    private Candles candles = new Candles("TEST", history, clock, Runnable::run);
    /** The second source, for the tests that have one. */
    private final List<Bar> others = new ArrayList<>();
    private boolean othersBroken;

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
        tick(wanted);
    }

    /** With little to read, so that older candles are asked for one by one. */
    private void tick(Timeframe... wanted) {
        candles.tick(Stream.of(wanted).map(t -> Map.entry(t, Span.DAYS_1)).toList());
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
        tick(Timeframe.M1, Timeframe.H1);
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
        tick(Timeframe.M1);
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

    private static long midnight(String day) {
        return Timeframe.midnight(LocalDate.parse(day));
    }

    @Test
    void hoursComeFromHalfHoursAndTheOlderOnesAsTheyAre() {
        for (int half = 8; half < 40; half++) {
            minutes.add(bar(midnight("2026-01-02") + half * 1800, half, half + 1, half, half, 100));
        }
        older.add(bar(midnight("2025-07-01") + 16 * 3600, 5, 6, 5, 5, 100));
        live(Timeframe.H1);
        assertEquals("30 from 2025-12-29T05:00:00Z", reads.getLast());
        assertEquals(16, candles.past(Timeframe.H1).size());
        Bar hour = candles.past(Timeframe.H1).getFirst();
        assertEquals(List.of(midnight("2026-01-02") + 4 * 3600, 8L, 10L, 8L, 9L, 200L), List.of(hour.time(), hour.open(), hour.high(), hour.low(), hour.close(), hour.volume()));
        candles.wantOlder(Timeframe.H1);
        assertEquals("Loading older prices…", candles.olderMessage(Timeframe.H1));
        tick(Timeframe.H1);
        assertEquals("60 before 2026-01-02T09:00:00Z", reads.getLast());
        assertEquals(17, candles.past(Timeframe.H1).size());
        assertFalse(candles.isComplete(Timeframe.H1));
    }

    @Test
    void aTimeHasTheSamePlaceInLargerCandles() {
        for (Timeframe t : List.of(Timeframe.H1, Timeframe.DAY)) {
            List<Bar> bars = new ArrayList<>();
            for (long time = t.start(midnight("2025-03-03")); bars.size() < 5; time = t.start(time + t.seconds() * 3 / 2)) {
                bars.add(bar(time, 1, 1, 1, 1, 1));
            }
            Timeline line = new Timeline(t, bars, List.of());
            for (double place : new double[]{0, 1, 2.5, 4}) {
                assertEquals(place, line.place(line.time(place)), 0.001, t + " " + place);
            }
        }
    }

    @Test
    void aFailureIsShownAndTriedAgain() {
        broken = true;
        live(Timeframe.M1);
        assertEquals("Schwab answered HTTP 500 for the price history", candles.message(Timeframe.M1));
        int before = reads.size();
        tick(Timeframe.M1);
        assertEquals(before, reads.size(), "not at once");
        broken = false;
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        clock.now = NOW.plusSeconds(11);
        tick(Timeframe.M1);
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
        tick(Timeframe.H1);
        assertEquals(1, candles.past(Timeframe.H1).size(), "nobody asked while there was nothing to see");
        candles.wantOlder(Timeframe.H1);
        assertEquals("Loading older prices…", candles.olderMessage(Timeframe.H1));
        tick(Timeframe.H1);
        assertNull(candles.olderMessage(Timeframe.H1));
        assertEquals("60 before 2026-01-02T20:00:00Z", reads.getLast());
        assertEquals(List.of(hour + 3600, hour + 7200, FRIDAY), candles.past(Timeframe.H1).stream().map(Bar::time).toList());
        tick(Timeframe.H1);
        assertEquals("60 before 2026-01-02T20:00:00Z", reads.getLast(), "one request brings one piece");
        for (int i = 0; i < 3; i++) {
            candles.wantOlder(Timeframe.H1);
            tick(Timeframe.H1);
        }
        assertEquals(older.getFirst(), candles.past(Timeframe.H1).getFirst());
        assertEquals(1, reads.stream().filter(r -> r.equals("60 before 2020-03-02T15:00:00Z")).count(), "the beginning is asked for once");
        assertNull(candles.olderMessage(Timeframe.H1));
    }

    /** Two candles on each of these days, at 10 AM and 3 PM. */
    private static List<Bar> on(String... days) {
        return Stream.of(days).flatMap(d -> Stream.of(10, 15).map(hour -> bar(midnight(d) + hour * 3600, 10, 12, 9, 11, 100))).toList();
    }

    @Test
    void aChartOfDaysCountsThoseWithTrades() {
        // Monday, after New Year's Day on Thursday. Some trades came on that evening and on the weekend.
        minutes.addAll(on("2025-12-29", "2025-12-30", "2025-12-31", "2026-01-01", "2026-01-02", "2026-01-04"));
        live(Timeframe.M1);
        // Nothing has traded today yet.
        assertEquals(midnight("2026-01-02"), candles.first(Timeframe.M1, Span.DAYS_1));
        assertEquals(midnight("2025-12-31"), candles.first(Timeframe.M1, Span.DAYS_2));
        quote(100, 5_000);
        quote(101, 5_300);
        assertEquals(midnight("2026-01-05"), candles.first(Timeframe.M1, Span.DAYS_1));
        assertEquals(midnight("2026-01-02"), candles.first(Timeframe.M1, Span.DAYS_2));
        assertEquals(midnight("2025-12-31"), candles.first(Timeframe.M1, Span.DAYS_3));
        assertNull(candles.olderMessage(Timeframe.M1), "nothing is missing");
    }

    @Test
    void aLongerChartIsReadAgainAndTheRestComesFromTheOlderOnes() {
        // The usual source only goes back to the 26th.
        minutes.addAll(on("2025-12-26", "2025-12-29", "2025-12-30", "2025-12-31", "2026-01-02"));
        older.addAll(on("2025-12-22", "2025-12-23", "2025-12-24"));
        live(Timeframe.M1);
        assertEquals("1 from 2025-12-29T05:00:00Z", reads.getLast());
        assertEquals(midnight("2025-12-29"), candles.first(Timeframe.M1, Span.DAYS_5), "as far as they are known");
        assertEquals("Loading older prices…", candles.olderMessage(Timeframe.M1));
        List<Map.Entry<Timeframe, Span>> both = List.of(Map.entry(Timeframe.M1, Span.DAYS_1), Map.entry(Timeframe.M1, Span.DAYS_5));
        int before = reads.size();
        candles.tick(both);
        assertEquals(List.of("1 from 2025-12-23T05:00:00Z"), reads.subList(before, reads.size()), "one request for both charts, and not to the other source");
        for (int i = 0; i < 3; i++) {
            assertEquals(midnight("2025-12-26"), candles.first(Timeframe.M1, Span.DAYS_5));
            candles.tick(both);
        }
        // That day could have begun earlier, so there was one more request.
        assertEquals("1 before 2025-12-26T15:00:00Z", reads.getLast());
        assertEquals(before + 2, reads.size());
        assertNull(candles.olderMessage(Timeframe.M1));
        tick(Timeframe.M1);
        assertEquals(before + 2, reads.size(), "a shorter chart has them already");
        assertEquals(midnight("2026-01-02"), candles.first(Timeframe.M1, Span.DAYS_1));
        assertEquals(12, candles.past(Timeframe.M1).size());
    }

    @Test
    void aYoungStockHasFewerDays() {
        minutes.addAll(on("2026-01-02"));
        live(Timeframe.M1);
        for (int i = 0; i < 3; i++) {
            assertEquals(midnight("2026-01-02"), candles.first(Timeframe.M1, Span.DAYS_1));
            candles.first(Timeframe.M1, Span.DAYS_5);
            candles.tick(List.of(Map.entry(Timeframe.M1, Span.DAYS_5)));
        }
        assertTrue(candles.isComplete(Timeframe.M1));
        int before = reads.size();
        assertEquals(midnight("2026-01-02"), candles.first(Timeframe.M1, Span.DAYS_5));
        candles.tick(List.of(Map.entry(Timeframe.M1, Span.DAYS_5)));
        assertEquals(before, reads.size());
        assertNull(candles.olderMessage(Timeframe.M1));
    }

    @Test
    void monthsAndYearsGoByTheCalendar() {
        for (String day : List.of("1990-01-02", "2025-01-03", "2025-01-06", "2025-12-31")) {
            days.add(bar(midnight(day), 10, 12, 9, 11, 1_000));
        }
        live(Timeframe.DAY);
        assertEquals(midnight("2025-01-05"), candles.first(Timeframe.DAY, Span.YEARS_1));
        assertEquals(midnight("2025-10-05"), candles.first(Timeframe.DAY, Span.MONTHS_3));
        assertEquals(midnight("1990-01-02"), candles.first(Timeframe.DAY, Span.ALL));
        days.removeFirst();
        candles.tick(List.of(Map.entry(Timeframe.DAY, Span.ALL)));
        assertEquals(1, reads.stream().filter(r -> r.equals("days")).count(), "all of them came at once");
    }

    @Test
    void aFailedLongerReadKeepsWhatIsThere() {
        minutes.addAll(on("2025-12-26", "2025-12-29", "2025-12-30", "2025-12-31", "2026-01-02"));
        live(Timeframe.M1);
        broken = true;
        candles.tick(List.of(Map.entry(Timeframe.M1, Span.DAYS_5)));
        candles.first(Timeframe.M1, Span.DAYS_5);
        assertEquals(8, candles.past(Timeframe.M1).size());
        assertNull(candles.message(Timeframe.M1));
        assertEquals("No older prices yet: Schwab answered HTTP 500 for the price history", candles.olderMessage(Timeframe.M1));
        broken = false;
        clock.now = NOW.plusSeconds(11);
        candles.tick(List.of(Map.entry(Timeframe.M1, Span.DAYS_5)));
        assertEquals(10, candles.past(Timeframe.M1).size());
    }

    @Test
    void olderCandlesOfAQuietStockBeginBeforeTheFirstDays() {
        live(Timeframe.M5);
        candles.wantOlder(Timeframe.M5);
        tick(Timeframe.M5);
        assertEquals("5 before 2025-12-29T05:00:00Z", reads.getLast());
        // All days come at once, so there is nothing to ask for.
        days.add(bar(FRIDAY, 10, 12, 9, 11, 1_000));
        tick(Timeframe.DAY);
        int before = reads.size();
        candles.wantOlder(Timeframe.DAY);
        tick(Timeframe.DAY);
        assertEquals(before, reads.size());
    }

    @Test
    void withoutOlderCandlesTheOthersStay() {
        minutes.add(bar(FRIDAY, 10, 12, 9, 11, 100));
        live(Timeframe.M1);
        broken = true;
        candles.wantOlder(Timeframe.M1);
        tick(Timeframe.M1);
        assertEquals("No older prices yet: Schwab answered HTTP 500 for the price history", candles.olderMessage(Timeframe.M1));
        assertNull(candles.message(Timeframe.M1));
        assertEquals(1, candles.past(Timeframe.M1).size());
        int before = reads.size();
        tick(Timeframe.M1);
        assertEquals(before, reads.size(), "not at once");
        broken = false;
        older.add(bar(FRIDAY - 60, 10, 12, 9, 11, 100));
        clock.now = NOW.plusSeconds(11);
        tick(Timeframe.M1);
        assertEquals(2, candles.past(Timeframe.M1).size());
    }

    @Test
    void withoutALoginItSaysSoAndReadsNothing() {
        state(Status.FAILED, "Log in to Schwab");
        tick(Timeframe.M1);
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
        tick(Timeframe.M1);
        assertEquals(1, candles.past(Timeframe.M1).size());
        assertTrue(candles.today(Timeframe.M1).isEmpty());
    }

    // With live trades of all exchanges

    private void trade(Instant at, String price, boolean setsLast) {
        candles.on(new FeedEvent.Trade("TEST", 0, "XNYS", new BigDecimal(price), BigDecimal.TEN, at, Arrival.now(), setsLast));
    }

    @Test
    void liveTradesSetThePricesAndQuotesAddTheShares() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        quote(100_000, 5_000);
        trade(NOW, "10.00", true);
        trade(NOW.plusSeconds(1), "10.04", true);
        trade(NOW.plusSeconds(2), "10.02", true);
        trade(NOW.plusSeconds(3), "12.00", false);
        // Schwab's last price is older than the trades.
        quote(100_100, 5_300);
        Bar b = newest(Timeframe.M1);
        assertEquals(List.of(MINUTE, 100_000L, 100_400L, 100_000L, 100_200L, 300L), List.of(b.time(), b.open(), b.high(), b.low(), b.close(), b.volume()));
    }

    @Test
    void aLateTradeDoesNotChangeAFinishedMinute() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        Bar done = bar(MINUTE, 100_000, 100_400, 99_900, 100_200, 900);
        candles.onMinute(done);
        trade(NOW, "10.50", true);
        assertEquals(done, newest(Timeframe.M1));
        trade(NOW.plusSeconds(60), "10.03", true);
        assertEquals(MINUTE + 60, newest(Timeframe.M1).time());
    }

    @Test
    void aFinishedMinuteOnlyKeepsThePricesOfTradesThatCount() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        trade(NOW, "10.00", true);
        Bar cut = bar(MINUTE, 100_000, 101_000, 99_000, 100_000, 900);
        candles.onMinute(cut);
        assertEquals(cut, newest(Timeframe.M1), "the first trades of this minute came before the connection");
        clock.now = NOW.plusSeconds(60);
        trade(clock.now, "10.00", true);
        trade(clock.now, "10.05", true);
        trade(clock.now, "17.00", false);
        trade(clock.now, "9.98", true);
        candles.onMinute(bar(MINUTE + 60, 100_000, 170_000, 99_800, 99_800, 5_000));
        Bar clean = bar(MINUTE + 60, 100_000, 100_500, 99_800, 99_800, 5_000);
        assertEquals(clean, newest(Timeframe.M1));
        // The same minute from the history.
        minutes.add(bar(MINUTE + 60, 100_000, 170_000, 99_800, 99_800, 5_100));
        clock.now = NOW.plusSeconds(301);
        tick(Timeframe.M1);
        assertEquals(bar(MINUTE + 60, 100_000, 100_500, 99_800, 99_800, 5_100), newest(Timeframe.M1));
    }

    @Test
    void aMinuteWithABreakIsTakenAsItComes() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        clock.now = NOW.plusSeconds(60);
        trade(clock.now, "10.00", true);
        candles.on(new FeedEvent.State(Status.RECONNECTING, "gone", clock.now));
        candles.on(new FeedEvent.State(Status.LIVE, "", clock.now));
        trade(clock.now, "10.01", true);
        Bar whole = bar(MINUTE + 60, 100_000, 100_900, 99_800, 99_800, 5_000);
        candles.onMinute(whole);
        assertEquals(whole, newest(Timeframe.M1), "the high can be from the break");
    }

    @Test
    void theMinuteBeforeTheMacSleptIsTakenAsItComes() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        clock.now = NOW.plusSeconds(60);
        trade(clock.now, "10.00", true);
        trade(clock.now, "10.10", true);
        clock.now = NOW.plusSeconds(5_400);
        candles.on(new FeedEvent.State(Status.RECONNECTING, "gone", clock.now));
        candles.on(new FeedEvent.State(Status.LIVE, "", clock.now));
        Bar whole = bar(MINUTE + 60, 100_000, 104_000, 100_000, 100_000, 5_000);
        minutes.add(whole);
        tick(Timeframe.M1);
        assertEquals(List.of(whole), candles.today(Timeframe.M1), "the high can be from after it fell asleep");
    }

    @Test
    void aMinuteThatBeganJustBeforeTheTradesCameIsTakenAsItComes() {
        live(Timeframe.M1);
        clock.now = Instant.ofEpochSecond(MINUTE + 60).plusMillis(800);
        candles.on(new FeedEvent.State(Status.LIVE, "", clock.now));
        trade(clock.now, "10.00", true);
        Bar whole = bar(MINUTE + 60, 100_000, 103_000, 100_000, 100_000, 5_000);
        candles.onMinute(whole);
        assertEquals(whole, newest(Timeframe.M1), "the high can be from the first second");
    }

    @Test
    void aMinuteThatWasCutIsWholeAgainIfTradesWereMissing() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        clock.now = NOW.plusSeconds(60);
        trade(clock.now, "10.00", true);
        trade(clock.now, "10.20", true);
        Bar whole = bar(MINUTE + 60, 100_000, 103_000, 100_000, 100_000, 5_000);
        candles.onMinute(whole);
        assertEquals(102_000, newest(Timeframe.M1).high());
        clock.now = Instant.ofEpochSecond(MINUTE + 125);
        candles.on(new FeedEvent.State(Status.RECONNECTING, "gone", clock.now));
        assertEquals(whole, newest(Timeframe.M1), "the high can be from the seconds before anyone noticed");
    }

    @Test
    void triesToConnectAgainDoNotCostMoreMinutes() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        for (int i = 1; i <= 4; i++) {
            clock.now = NOW.plusSeconds(60 * i);
            trade(clock.now, "10.00", true);
        }
        for (int i = 0; i < 5; i++) {
            candles.on(new FeedEvent.State(Status.RECONNECTING, "gone", clock.now));
        }
        for (int i = 1; i <= 4; i++) {
            candles.onMinute(bar(MINUTE + 60 * i, 100_000, 170_000, 100_000, 100_000, 5_000));
        }
        assertEquals(List.of(100_000L, 100_000L, 170_000L, 170_000L), candles.today(Timeframe.M1).stream().map(Bar::high).toList());
    }

    /** From here on the history has a second source. */
    private void check() {
        candles = new Candles("TEST", new CheckedPrices(history, (symbol, size, from) -> {
            if (othersBroken) {
                throw new IOException("Alpaca answered HTTP 500 for prices");
            }
            return others.stream().filter(b -> b.time() >= from.getEpochSecond()).toList();
        }), clock, Runnable::run);
    }

    @Test
    void aWickOfTodayDoesNotComeBackWhenTheCheckFails() {
        check();
        long time = MINUTE - 600;
        Bar clean = bar(time, 100_000, 101_000, 99_000, 100_000, 500);
        minutes.add(bar(time, 100_000, 170_000, 99_000, 100_000, 500));
        others.add(clean);
        live(Timeframe.M1);
        assertEquals(List.of(clean), candles.today(Timeframe.M1));
        othersBroken = true;
        clock.now = NOW.plusSeconds(301);
        reads.clear();
        tick(Timeframe.M1);
        assertEquals(1, reads.size());
        assertEquals(List.of(clean), candles.today(Timeframe.M1));
        // After a break Schwab's stream repeats its last minute.
        candles.onMinute(minutes.getFirst());
        assertEquals(List.of(clean), candles.today(Timeframe.M1));
        // A minute that is new is better with a wick than not there.
        Bar wick = bar(time + 60, 100_000, 170_000, 99_000, 100_000, 500);
        minutes.add(wick);
        others.add(bar(time + 60, 100_000, 101_000, 99_000, 100_000, 500));
        clock.now = clock.now.plusSeconds(61);
        tick(Timeframe.M1);
        assertEquals(List.of(clean, wick), candles.today(Timeframe.M1));
        othersBroken = false;
        clock.now = clock.now.plusSeconds(61);
        tick(Timeframe.M1);
        assertEquals(List.of(clean, others.getLast()), candles.today(Timeframe.M1), "it does not take 5 minutes to try again");
    }

    @Test
    void earlierDaysAreCheckedLaterIfThatFailed() {
        check();
        Bar wick = bar(FRIDAY, 100_000, 170_000, 99_000, 100_000, 500), clean = bar(FRIDAY, 100_000, 101_000, 99_000, 100_000, 500);
        minutes.add(wick);
        others.add(clean);
        othersBroken = true;
        live(Timeframe.M1);
        List<Bar> unchecked = candles.past(Timeframe.M1);
        assertEquals(List.of(wick), unchecked);
        clock.now = NOW.plusSeconds(61);
        tick(Timeframe.M1);
        assertSame(unchecked, candles.past(Timeframe.M1), "the same candles are not drawn again");
        othersBroken = false;
        clock.now = NOW.plusSeconds(122);
        tick(Timeframe.M1);
        assertEquals(List.of(clean), candles.past(Timeframe.M1));
        reads.clear();
        clock.now = NOW.plusSeconds(200);
        tick(Timeframe.M1);
        assertEquals(List.of(), reads, "once is enough");
        // The chart goes further back while the second source is gone again.
        Bar before = bar(FRIDAY - 86_400, 100_000, 170_000, 99_000, 100_000, 500);
        minutes.addFirst(before);
        others.addFirst(clean.at(before.time()));
        othersBroken = true;
        candles.tick(List.of(Map.entry(Timeframe.M1, Span.DAYS_5)));
        assertEquals(List.of(before, clean), candles.past(Timeframe.M1));
        assertNull(candles.olderMessage(Timeframe.M1));
        othersBroken = false;
        clock.now = NOW.plusSeconds(262);
        // It checks all of it, also if the chart does not go that far any more.
        tick(Timeframe.M1);
        assertEquals(others, candles.past(Timeframe.M1));
    }

    @Test
    void withoutTradesTheQuotesSetThePricesAgain() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        quote(100_000, 5_000);
        trade(NOW, "10.00", true);
        candles.on(new FeedEvent.State(Status.RECONNECTING, "gone", NOW));
        quote(100_700, 5_100);
        assertEquals(100_700, newest(Timeframe.M1).close());
    }

    private void limits(long up, long down, long time) {
        candles.on(new FeedEvent.Limits("TEST", up, down, Instant.ofEpochSecond(time)));
    }

    @Test
    void priceLimitsApplyUntilTheNextOnesOrABreak() {
        live(Timeframe.M1);
        candles.on(new FeedEvent.State(Status.LIVE, "", NOW));
        // From an earlier day.
        limits(110, 90, FRIDAY);
        assertEquals(List.of(), candles.limits());
        limits(220, 180, MINUTE);
        long version = candles.version();
        limits(240, 200, MINUTE + 30);
        assertTrue(candles.version() > version);
        assertEquals(List.of(new Limits(MINUTE, MINUTE + 30, 220, 180), new Limits(MINUTE + 30, Long.MAX_VALUE, 240, 200)), candles.limits());
        // There are none during a pause.
        limits(0, 0, MINUTE + 40);
        assertEquals(new Limits(MINUTE + 30, MINUTE + 40, 240, 200), candles.limits().getLast());
        limits(250, 210, MINUTE + 50);
        clock.now = Instant.ofEpochSecond(MINUTE + 100);
        candles.on(new FeedEvent.State(Status.RECONNECTING, "", clock.now));
        assertEquals(new Limits(MINUTE + 50, MINUTE + 100, 250, 210), candles.limits().getLast());
        clock.now = NOW.plusSeconds(86_400);
        tick(Timeframe.M1);
        assertEquals(List.of(), candles.limits());
    }
}
