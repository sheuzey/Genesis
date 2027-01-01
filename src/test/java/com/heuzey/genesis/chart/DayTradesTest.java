package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Print;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DayTradesTest {

    /** A Monday at 10 AM in New York, four seconds into a candle. */
    private static final Instant NOW = Instant.parse("2026-01-05T15:00:04Z");
    private static final long SLOT = NOW.getEpochSecond() - 4;

    private final TestClock clock = new TestClock();
    /** All trades that there were, whether or not they also came live. */
    private final List<Print> market = new ArrayList<>();
    private final List<String> reads = new ArrayList<>();
    private int page = Integer.MAX_VALUE;
    private boolean broken;
    private boolean none;
    private final PriceHistory history = new PriceHistory() {
        @Override
        public List<Bar> minutes(String symbol, int size, Instant from) {
            return List.of();
        }

        @Override
        public List<Bar> days(String symbol) {
            return List.of();
        }

        @Override
        public Older older() {
            return null;
        }

        @Override
        public Trades trades(String symbol, Instant from, Instant to) throws IOException {
            reads.add(from.getEpochSecond() - SLOT + " to " + (to.getEpochSecond() - SLOT));
            if (broken) {
                throw new IOException("Alpaca answered HTTP 500 for trades");
            }
            if (none) {
                return null;
            }
            List<Print> found = market.stream().filter(p -> p.time() >= from.getEpochSecond() && p.time() < to.getEpochSecond())
                    .sorted(Comparator.comparing(Print::nanos).reversed()).toList();
            return new Trades(found.subList(0, Math.min(page, found.size())), found.size() <= page);
        }
    };
    private final DayTrades trades = new DayTrades("TEST", history, clock, Runnable::run);

    @BeforeEach
    void start() {
        clock.now = NOW;
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    /** @param second after the start of the first candle */
    private void past(long second, String price, long shares) {
        market.add(new Print((SLOT + second) * 1_000_000_000L, px(price), shares, true, true));
    }

    /** One that comes live, and that the history has too. */
    private void trade(long second, String price, long shares) {
        past(second, price, shares);
        live(second, price, shares, true, true);
    }

    private void live(long second, String price, long shares, boolean setsLast, boolean atMarket) {
        trades.on(new FeedEvent.Trade("TEST", 1, "V", new BigDecimal(price), BigDecimal.valueOf(shares), Instant.ofEpochSecond(SLOT + second), Arrival.now(), setsLast, atMarket));
    }

    private void state(Status status) {
        trades.on(new FeedEvent.State(status, "", clock.now));
        trades.tick();
    }

    private void at(long second) {
        clock.now = Instant.ofEpochSecond(SLOT + second);
        trades.tick();
    }

    private Map<Long, Long> all() {
        return trades.shares(0, Long.MAX_VALUE);
    }

    private List<Bar> bars() {
        List<Bar> all = new ArrayList<>(trades.past());
        all.addAll(trades.newest());
        return all;
    }

    @Test
    void noTradeCountsTwiceWhereTheHistoryMeetsTheLiveTrades() {
        past(-3_600, "10.00", 100);
        past(-5, "10.02", 200);
        past(1, "10.01", 300);
        state(Status.LIVE);
        trade(5, "10.01", 50);
        trade(12, "10.03", 70);
        assertEquals(Map.of(px("10.00"), 100L, px("10.02"), 200L, px("10.01"), 50L, px("10.03"), 70L), all());
        // A moment later the history has all of the candle that was going on.
        at(14);
        assertEquals(Map.of(px("10.00"), 100L, px("10.02"), 200L, px("10.01"), 350L, px("10.03"), 70L), all());
        assertTrue(trades.isWhole());
        assertEquals(List.of(-3_600L, -10L, 0L, 10L), bars().stream().map(b -> b.time() - SLOT).toList());
        assertEquals(Bar.of(SLOT, px("10.01"), px("10.01"), px("10.01"), px("10.01"), 350), bars().get(2));
    }

    @Test
    void aCandleHasThePricesOfTheTradesThatCount() {
        state(Status.LIVE);
        at(20);
        live(21, "9.00", 5, false, true);
        live(21, "10.00", 100, true, true);
        live(22, "55.00", 1_000, false, false);
        live(23, "10.20", 100, true, true);
        live(24, "9.90", 40, false, true);
        live(25, "10.10", 100, true, true);
        Bar bar = bars().getLast();
        assertEquals(List.of(px("10.00"), px("10.20"), px("10.00"), px("10.10"), 345L), List.of(bar.open(), bar.high(), bar.low(), bar.close(), bar.volume()));
        assertEquals(40, all().get(px("9.90")), "an odd lot changed hands at its price");
        assertNull(all().get(px("55.00")), "a report at an average price did not");
    }

    @Test
    void aLongDayComesInPagesNewestFirst() {
        for (int i = 1; i <= 9; i++) {
            past(-10 * i, "10.0" + i, 100);
            past(-10 * i + 1, "10.0" + i, 100);
        }
        page = 4;
        state(Status.LIVE);
        assertTrue(trades.isWhole());
        assertEquals(9, all().size());
        assertTrue(all().values().stream().allMatch(s -> s == 200), "the candle at the edge of a page is read whole");
        assertTrue(reads.size() > 3);
    }

    @Test
    void whatCameDuringABreakIsReadAgain() {
        state(Status.LIVE);
        at(14);
        trade(31, "10.00", 100);
        past(35, "10.05", 500);
        past(70, "10.06", 600);
        clock.now = Instant.ofEpochSecond(SLOT + 95);
        state(Status.RECONNECTING);
        assertFalse(trades.isWhole());
        state(Status.LIVE);
        at(104);
        assertEquals(Map.of(px("10.00"), 100L, px("10.05"), 500L, px("10.06"), 600L), all());
        assertTrue(trades.isWhole());
    }

    @Test
    void aFailureIsToldAndTriedAgain() {
        broken = true;
        past(-60, "10.00", 100);
        state(Status.LIVE);
        assertFalse(trades.isWhole());
        assertEquals("Alpaca answered HTTP 500 for trades", trades.failure());
        int before = reads.size();
        at(5);
        assertEquals(before, reads.size(), "not at once");
        broken = false;
        at(15);
        assertTrue(trades.isWhole());
        assertNull(trades.failure());
        assertEquals(Map.of(px("10.00"), 100L), all());
    }

    @Test
    void aNewDayStartsOver() {
        past(-60, "10.00", 100);
        state(Status.LIVE);
        assertFalse(all().isEmpty());
        at(86_400);
        assertEquals(Map.of(), all());
        live(86_405, "11.00", 10, true, true);
        assertEquals(Map.of(px("11.00"), 10L), all());
    }

    @Test
    void aFeedWithoutTradesSaysSo() {
        none = true;
        state(Status.LIVE);
        assertFalse(trades.isWhole());
        assertNotNull(trades.failure());
        assertEquals(1, reads.size());
        at(60);
        assertEquals(1, reads.size());
    }
}
