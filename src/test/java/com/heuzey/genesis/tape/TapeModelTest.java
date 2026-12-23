package com.heuzey.genesis.tape;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TapeModelTest {

    private static final Instant NOON = Instant.parse("2026-01-05T17:00:00Z");
    private final TapeModel model = new TapeModel();

    private void trade(long id, String price, int size) {
        model.apply(new FeedEvent.Trade("X", id, "V", new BigDecimal(price), BigDecimal.valueOf(size), Set.of("@"), NOON, Arrival.now()));
    }

    private void quote(String bid, String ask) {
        model.apply(new FeedEvent.Quote("X", bid == null ? null : new BigDecimal(bid), ask == null ? null : new BigDecimal(ask)));
    }

    private void correct(long id, long newId, String price, int size) {
        model.apply(new FeedEvent.Correction("X", "V", id, newId, new BigDecimal(price), BigDecimal.valueOf(size), Set.of("@")));
    }

    private void state(Status status, Instant at) {
        model.apply(new FeedEvent.State(status, "", at));
    }

    @Test
    void colorsByTheQuoteAtTheTimeOfTheTrade() {
        trade(1, "10.00", 1);
        quote("10.00", "10.02");
        trade(2, "10.02", 1);
        trade(3, "10.03", 1);
        trade(4, "10.01", 1);
        trade(5, "10.0", 1);
        quote("11.00", "11.02");
        quote(null, null);
        trade(6, "11.05", 1);
        TapeRow.Side[] expected = {TapeRow.Side.NEUTRAL, TapeRow.Side.BUY, TapeRow.Side.BUY, TapeRow.Side.NEUTRAL,
                TapeRow.Side.SELL, TapeRow.Side.NEUTRAL};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], model.row(i).side(), "row " + i);
        }
    }

    @Test
    void appliesCorrectionsAndCancelsInPlace() {
        quote("10.00", "10.02");
        trade(1, "10.02", 100);
        trade(2, "10.02", 100);
        correct(1, 50, "10.00", 40);
        assertEquals(new BigDecimal("10.00"), model.row(0).price());
        assertEquals(TapeRow.Side.SELL, model.row(0).side());
        assertTrue(model.row(0).corrected());
        model.apply(new FeedEvent.Cancel("X", "V", 50));
        assertTrue(model.row(0).cancelled());
        assertFalse(model.row(1).cancelled());
        // Same id on another exchange is a different trade.
        model.apply(new FeedEvent.Cancel("X", "Q", 2));
        assertFalse(model.row(1).cancelled());
        assertEquals(1, model.unmatched());
        assertEquals(2, model.size());
    }

    @Test
    void theSizeFilterHidesButNeverForgets() {
        for (int i = 1; i <= 1000; i++) {
            trade(i, "10.00", i);
        }
        model.setMinimumSize(BigDecimal.valueOf(900));
        assertEquals(101, model.size());
        assertEquals(1000, model.trades());
        trade(1001, "10.00", 5);
        trade(1002, "10.00", 5000);
        assertEquals(102, model.size());
        correct(950, 5000, "10.00", 1);
        assertEquals(101, model.size());
        correct(1, 5001, "10.00", 950);
        assertEquals(102, model.size());
        assertEquals(BigDecimal.valueOf(950), model.row(0).size());
        model.setMinimumSize(BigDecimal.ZERO);
        assertEquals(1002, model.size());
    }

    @Test
    void aReconnectLeavesOneVisibleGapAndForgetsTheOldQuote() {
        state(Status.CONNECTING, NOON);
        state(Status.LIVE, NOON);
        quote("10.00", "10.02");
        trade(1, "10.02", 100);
        state(Status.RECONNECTING, NOON.plusSeconds(5));
        state(Status.CONNECTING, NOON.plusSeconds(6));
        state(Status.RECONNECTING, NOON.plusSeconds(7));
        state(Status.LIVE, NOON.plusSeconds(9));
        trade(2, "10.02", 100);
        assertEquals(3, model.size());
        assertTrue(model.row(1).isGap());
        assertEquals(NOON.plusSeconds(5), model.row(1).time());
        assertEquals(NOON.plusSeconds(9), model.row(1).gapEnd());
        assertEquals(TapeRow.Side.NEUTRAL, model.row(2).side());
        assertEquals(2, model.trades());
        model.setMinimumSize(BigDecimal.valueOf(1000));
        assertEquals(1, model.size());
    }

    @Test
    void marksExtendedHours() {
        assertFalse(TapeModel.isExtended(NOON, Set.of("@")));
        assertTrue(TapeModel.isExtended(NOON, Set.of("U")));
        assertTrue(TapeModel.isExtended(Instant.parse("2026-01-05T14:29:59.999Z"), Set.of()));
        assertFalse(TapeModel.isExtended(Instant.parse("2026-01-05T14:30:00Z"), Set.of()));
        assertTrue(TapeModel.isExtended(Instant.parse("2026-01-05T21:00:00Z"), Set.of("@")));
        assertFalse(TapeModel.isExtended(Instant.parse("2026-01-05T21:00:02Z"), Set.of("6")));
        // The same clock time in summer is an hour earlier in UTC.
        assertFalse(TapeModel.isExtended(Instant.parse("2026-07-06T13:30:00Z"), Set.of()));
    }

    private void tradeAt(long id, Instant received, int size) {
        model.apply(new FeedEvent.Trade("X", id, "V", BigDecimal.TEN, BigDecimal.valueOf(size), Set.of(), received,
                new Arrival(0, received)));
    }

    @Test
    void memoryStaysLevelOverHundredsOfThousandsOfTrades() {
        // 100 a second for 50 minutes, keeping 4 minutes.
        for (int i = 1; i <= 300_000; i++) {
            Instant now = NOON.plusMillis(i * 10L);
            tradeAt(i, now, 100);
            model.forgetBefore(now.minusSeconds(240));
        }
        assertEquals(300_000, model.trades());
        assertEquals(24_001, model.kept());
        assertEquals(24_001, model.size());
    }

    @Test
    void timesKeepTheirNanoseconds() {
        Instant t = Instant.parse("2026-01-05T17:00:00.123456789Z");
        tradeAt(1, t, 100);
        assertEquals(t, model.row(0).time());
        assertEquals(1, model.kept());
        model.forgetBefore(t);
        assertEquals(1, model.kept());
        model.forgetBefore(t.plusNanos(1));
        assertEquals(0, model.kept());
    }

    @Test
    void aFullTapeStaysSmallAndCorrectionsStayFast() {
        // Made fresh for each trade, as the feeds do.
        for (int i = 1; i <= 200_000; i++) {
            model.apply(new FeedEvent.Trade("X", i, new String("V"), new BigDecimal("100." + (10 + i % 80)), new BigDecimal(1 + i % 900),
                    Set.of(), NOON, new Arrival(0, NOON)));
        }
        assertSame(model.row(10).price(), model.row(90).price());
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            model.apply(new FeedEvent.Cancel("X", "V", 1));
        }
        assertTrue(model.row(0).cancelled());
        double each = (System.nanoTime() - start) / 20e6;
        assertTrue(each < 10, "the oldest of 200,000 trades took " + each + " ms to find");
    }

    @Test
    void forgettingRespectsTheFilterAndCorrectedTrades() {
        for (int i = 0; i < 10; i++) {
            tradeAt(i, NOON.plusSeconds(i), i % 2 == 0 ? 1000 : 1);
        }
        correct(0, 100, "10.00", 1000);
        model.setMinimumSize(BigDecimal.valueOf(500));
        assertEquals(5, model.size());
        assertEquals(2, model.forgetBefore(NOON.plusSeconds(4)));
        assertEquals(3, model.size());
        assertEquals(6, model.kept());
        // A late cancel for a forgotten trade is harmless.
        model.apply(new FeedEvent.Cancel("X", "V", 100));
        assertEquals(1, model.unmatched());
        assertEquals(3, model.forgetBefore(NOON.plusSeconds(60)));
        assertEquals(0, model.size());
    }

    @Test
    void aPausedViewStaysOnItsTradesAsOldOnesGo() {
        TapeScroll s = new TapeScroll();
        s.scrollBy(30, 100, 20);
        assertEquals(69, s.first(100, 20));
        s.oldestRemoved(10);
        assertEquals(59, s.first(90, 20));
        // Once its trades expire, the view moves on to the oldest that are left.
        s.oldestRemoved(50);
        assertEquals(19, s.first(40, 20));
        assertEquals(-1, s.first(0, 20));
    }

    @Test
    void scrollingDownHoldsStillWhileTradesArrive() {
        TapeScroll s = new TapeScroll();
        assertEquals(-1, s.first(0, 20));
        assertEquals(99, s.first(100, 20));
        s.scrollBy(30, 100, 20);
        assertFalse(s.live());
        assertEquals(69, s.first(100, 20));
        assertEquals(69, s.first(5000, 20));
        // The oldest trade stops at the bottom row.
        s.scrollBy(100_000, 5000, 20);
        assertEquals(19, s.first(5000, 20));
        s.scrollBy(-100_000, 5000, 20);
        assertTrue(s.live());
        // Nothing to scroll when everything fits.
        s.scrollBy(1, 10, 20);
        assertTrue(s.live());
        s.scrollBy(5, 100, 20);
        s.jumpToLive();
        assertEquals(99, s.first(100, 20));
    }
}
