package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.Halt.Mark;
import com.heuzey.genesis.feed.Halt.Phase;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HaltTest {

    private static final Instant TEN = Instant.parse("2026-12-28T15:00:00Z");

    private final HaltTracker tracker = new HaltTracker();

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private void pause(String up, String down, String reference) {
        tracker.limits(px(up), px(down));
        assertTrue(tracker.halted("Volatility pause", true, TEN));
        assertTrue(tracker.reference(px(reference), TEN.plusMillis(20)));
    }

    private void range(String low, String high) {
        assertEquals(low, Px.format(tracker.halt().price(Mark.REOPEN_LOW)));
        assertEquals(high, Px.format(tracker.halt().price(Mark.REOPEN_HIGH)));
    }

    /** The first is the example in NYSE's own document about these pauses. */
    @Test
    void aPauseCanOnlyReopenWithinARange() {
        pause("110.00", "90.00", "90.00");
        range("85.50", "110.00");
        assertEquals(px("90.00"), tracker.halt().price(Mark.REFERENCE));
        assertEquals(TEN.plusSeconds(300), tracker.halt().earliest());
    }

    @Test
    void theRangeEndsBeyondTheLimitThatCausedThePause() {
        pause("5.50", "4.50", "5.50");
        range("4.50", "5.78");
    }

    @Test
    void cheapStocksGetFifteenCents() {
        pause("2.50", "2.10", "2.50");
        range("2.10", "2.65");
    }

    @Test
    void theExchangesRangeCountsInsteadOfAWorkedOutOne() {
        tracker.limits(px("5.50"), px("4.50"));
        // It can come just before the pause itself.
        assertFalse(tracker.collar(px("5.50"), px("4.45"), px("5.80"), TEN.minusMillis(20)));
        assertTrue(tracker.halted("Volatility pause", true, TEN));
        range("4.45", "5.80");
        assertTrue(tracker.halt().exact());
        assertFalse(tracker.collar(px("5.50"), px("4.45"), px("5.80"), TEN.plusSeconds(1)), "said again, not longer");
        assertTrue(tracker.collar(px("5.50"), px("4.45"), px("6.10"), TEN.plusSeconds(300)));
        range("4.45", "6.10");
        assertEquals(1, tracker.halt().extensions());
        assertEquals(TEN.plusSeconds(600), tracker.halt().earliest());
    }

    @Test
    void theNextPauseDoesNotKeepTheRangeOfTheLast() {
        tracker.limits(px("5.50"), px("4.50"));
        tracker.halted("Volatility pause", true, TEN);
        tracker.collar(px("5.50"), px("4.50"), px("5.78"), TEN);
        tracker.collar(px("5.50"), px("4.50"), px("6.06"), TEN.plusSeconds(300));
        assertTrue(tracker.trading(TEN.plusSeconds(310)));
        tracker.halted("Volatility pause", true, TEN.plusSeconds(340));
        assertFalse(tracker.halt().exact());
        assertEquals(0, tracker.halt().price(Mark.REOPEN_HIGH));
    }

    @Test
    void aNewsHaltCanHaveARangeToo() {
        tracker.halted("News pending", false, TEN);
        assertTrue(tracker.collar(px("5.00"), px("4.50"), px("5.50"), TEN.plusSeconds(1200)));
        range("4.50", "5.50");
        assertNull(tracker.halt().earliest());
        assertTrue(tracker.collar(px("5.00"), px("4.25"), px("5.75"), TEN.plusSeconds(1500)));
        assertEquals(0, tracker.halt().extensions());
    }

    @Test
    void theRangeNeverReachesZero() {
        pause("0.20", "0.12", "0.12");
        range("0.0001", "0.20");
    }

    @Test
    void theReferencePriceCanComeFirst() {
        tracker.limits(px("5.50"), px("4.50"));
        assertFalse(tracker.reference(px("5.50"), TEN));
        tracker.halted("Volatility pause", true, TEN.plusMillis(5));
        range("4.50", "5.78");
    }

    @Test
    void aReferencePriceOfAnEarlierPauseDoesNotCount() {
        pause("5.50", "4.50", "5.50");
        tracker.trading(TEN.plusSeconds(300));
        tracker.limits(px("6.00"), px("5.00"));
        tracker.halted("Volatility pause", true, TEN.plusSeconds(900));
        assertEquals(0, tracker.halt().price(Mark.REFERENCE));
        assertEquals(px("6.00"), tracker.halt().price(Mark.LIMIT_UP));
        tracker.reference(px("5.00"), TEN.plusSeconds(901));
        range("4.75", "6.00");
        assertEquals(0, tracker.halt().extensions());
    }

    /** If Alpaca's price is something else after all, no range may be made up from it. */
    @Test
    void withoutAMatchingLimitThereIsNoRange() {
        pause("5.50", "4.50", "5.12");
        assertEquals(List.of(Mark.LIMIT_UP, Mark.LIMIT_DOWN, Mark.REFERENCE), tracker.halt().levels().stream().map(Halt.Level::mark).toList());
        HaltTracker other = new HaltTracker();
        other.halted("Volatility pause", true, TEN);
        other.reference(px("5.50"), TEN);
        assertEquals(List.of(new Halt.Level(Mark.REFERENCE, px("5.50"))), other.halt().levels());
    }

    @Test
    void limitsThatChangeDuringThePauseDoNotMoveTheRange() {
        pause("5.50", "4.50", "5.50");
        assertFalse(tracker.limits(0, 0));
        assertFalse(tracker.limits(px("7.00"), px("6.00")));
        range("4.50", "5.78");
    }

    @Test
    void eachNewReferencePriceMakesThePauseLonger() {
        pause("5.50", "4.50", "5.50");
        assertFalse(tracker.reference(px("5.50"), TEN.plusSeconds(1)));
        assertTrue(tracker.reference(px("5.50"), TEN.plusSeconds(301)));
        assertEquals(1, tracker.halt().extensions());
        assertEquals(TEN.plusSeconds(601), tracker.halt().earliest());
        tracker.reference(px("5.50"), TEN.plusSeconds(601));
        assertEquals(2, tracker.halt().extensions());
        // Now it no longer waits for the end of the five minutes.
        assertEquals(TEN.plusSeconds(601), tracker.halt().earliest());
        range("4.50", "5.78");
    }

    @Test
    void quotingDoesNotEndAPause() {
        pause("5.50", "4.50", "5.50");
        assertTrue(tracker.quoting("Volatility pause", TEN.plusMillis(30)));
        assertEquals(Phase.QUOTING, tracker.halt().phase());
        assertEquals(TEN, tracker.halt().since());
        assertEquals(TEN.plusSeconds(300), tracker.halt().earliest());
        range("4.50", "5.78");
        assertTrue(tracker.trading(TEN.plusSeconds(302)));
        assertFalse(tracker.halt().isOn());
        assertEquals(List.of(), tracker.halt().levels());
        assertFalse(tracker.trading(TEN.plusSeconds(303)));
    }

    @Test
    void newsDuringAPauseBeginsAnotherHalt() {
        pause("5.50", "4.50", "5.50");
        tracker.halted("News pending", false, TEN.plusSeconds(60));
        assertEquals(new Halt(Phase.HALTED, "News pending", false, TEN.plusSeconds(60), null, 0, List.of()), tracker.halt());
        tracker.halted("News released", false, TEN.plusSeconds(600));
        assertEquals("News released", tracker.halt().reason());
        assertEquals(TEN.plusSeconds(60), tracker.halt().since());
        tracker.quoting("", TEN.plusSeconds(900));
        assertEquals("News released", tracker.halt().reason());
    }

    @Test
    void aLaterTradeEndsAHalt() {
        tracker.halted("News pending", false, TEN);
        assertFalse(tracker.traded(TEN.minusSeconds(1)));
        assertFalse(tracker.traded(TEN.plusSeconds(2)));
        assertTrue(tracker.halt().isOn());
        assertTrue(tracker.traded(TEN.plusSeconds(600)));
        assertFalse(tracker.halt().isOn());
        assertFalse(tracker.traded(TEN.plusSeconds(601)));
    }

    @Test
    void theBrokerFillsInWhatTheTradeFeedLeavesOut() {
        MarketState m = new MarketState();
        m.onHalted(false);
        assertNull(m.halt());
        m.onHalted(true);
        assertTrue(m.halt().isOn());
        assertNull(m.halt().since());
        pause("5.50", "4.50", "5.50");
        m.on(new FeedEvent.HaltChange("TEST", tracker.halt()));
        // The broker says it again, but knows less.
        m.onHalted(true);
        assertEquals(tracker.halt(), m.halt());
        long version = m.version();
        m.onHalted(false);
        assertFalse(m.halt().isOn());
        assertTrue(m.version() > version);
    }

    @Test
    void theMadeUpMarketActsOutEachKindOfHalt() {
        MadeUpHalt made = new MadeUpHalt();
        List<Halt> seen = new ArrayList<>();
        long cents = MadeUpHalt.PRICE;
        for (long ms = 2; ms < 220_000; ms += 2) {
            cents = made.next(ms, cents, TEN.plusMillis(ms));
            assertTrue(cents >= 430 && cents <= 570, "at " + ms + ": " + cents);
            if (made.halt() != null && (seen.isEmpty() || seen.getLast() != made.halt())) {
                seen.add(made.halt());
            }
        }
        assertEquals(List.of(Phase.HALTED, Phase.TRADING, Phase.HALTED, Phase.HALTED, Phase.TRADING, Phase.HALTED, Phase.QUOTING, Phase.TRADING),
                seen.stream().limit(8).map(Halt::phase).toList());
        assertEquals("5.78", Px.format(seen.get(0).price(Mark.REOPEN_HIGH)));
        assertEquals("4.28", Px.format(seen.get(2).price(Mark.REOPEN_LOW)));
        assertEquals(1, seen.get(3).extensions());
        assertEquals("News pending", seen.get(6).reason());
    }
}
