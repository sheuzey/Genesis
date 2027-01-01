package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Pivots.Level;
import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PivotsTest {

    private static final int WICK = 300;

    /** Candles that go from one of these prices to the next in so many steps, each with a wick on both sides of its body. */
    private static List<Bar> path(int steps, long... corners) {
        List<Bar> bars = new ArrayList<>();
        for (int c = 1; c < corners.length; c++) {
            for (int i = 0; i < steps; i++) {
                long open = corners[c - 1] + (corners[c] - corners[c - 1]) * i / steps;
                long close = corners[c - 1] + (corners[c] - corners[c - 1]) * (i + 1) / steps;
                bars.add(Bar.of(bars.size() * 60L, open, Math.max(open, close) + WICK, Math.min(open, close) - WICK, close, 100));
            }
        }
        return bars;
    }

    /** The same candles, but those with this high or low have so many shares. At a corner these are two: the one before it and the one after it. */
    private static List<Bar> busy(List<Bar> bars, long price, long shares) {
        assertTrue(bars.stream().anyMatch(b -> b.high() == price || b.low() == price));
        return bars.stream().map(b -> b.high() == price || b.low() == price ? Bar.of(b.time(), b.open(), b.high(), b.low(), b.close(), shares) : b).toList();
    }

    /** From the lowest to the highest. */
    private static List<Long> prices(Pivots found) {
        return found.levels().stream().map(Level::price).sorted().toList();
    }

    private static Pivots minutes(List<Bar> bars) {
        return Pivots.of(Timeframe.M1, bars);
    }

    private static Level level(long price, double strength, Timeframe... from) {
        return new Level(price, List.of(from), strength);
    }

    /** These prices, all from the same candles. */
    private static Pivots pivots(double apart, Timeframe from, long... prices) {
        return new Pivots(Arrays.stream(prices).mapToObj(p -> level(p, 1, from)).toList(), apart);
    }

    @Test
    void theTurnsAreAtTheEndsOfTheWicks() {
        Pivots found = minutes(path(10, 1_000_000, 900_000, 1_200_000, 1_050_000, 1_400_000, 1_280_000));
        assertEquals(List.of(900_000L - WICK, 1_050_000L - WICK, 1_200_000L + WICK, 1_400_000L + WICK), prices(found));
        assertTrue(found.levels().stream().allMatch(l -> l.name().equals("PIVOT 1m")));
    }

    @Test
    void anAreaHasOneLevelAtItsHighestHigh() {
        // Three highs within 1%, and then the price falls away.
        Pivots found = minutes(path(8, 1_000_000, 1_400_000, 1_100_000, 1_195_000, 1_120_000, 1_205_000, 1_110_000, 1_199_000, 900_000));
        assertEquals(List.of(1_205_000L + WICK), prices(found).stream().filter(p -> p > 1_180_000 && p < 1_220_000).toList());
    }

    @Test
    void ofSeveralTurnsAtSimilarPricesTheOneWithTheMostSharesHasTheLevel() {
        List<Bar> bars = path(8, 1_000_000, 1_400_000, 1_100_000, 1_195_000, 1_120_000, 1_205_000, 1_110_000, 1_199_000, 900_000);
        long lowest = 1_195_000 + WICK;
        assertEquals(List.of(lowest), there(busy(bars, lowest, 500)));
        assertEquals(List.of(1_205_000L + WICK), there(busy(bars, lowest, 110)), "about as many as the others, so the highest");
        List<Bar> none = bars.stream().map(b -> Bar.of(b.time(), b.open(), b.high(), b.low(), b.close(), 0)).toList();
        assertEquals(there(bars), there(none), "without any shares at all");
    }

    private static List<Long> there(List<Bar> bars) {
        return prices(minutes(bars)).stream().filter(p -> p > 1_180_000 && p < 1_220_000).toList();
    }

    @Test
    void aTurnWithManySharesCountsMore() {
        // Of seven stops on the way up, only the newest five below the last price get a level.
        List<Bar> bars = path(6, 1_000_000, 1_100_000, 1_040_000, 1_250_000, 1_180_000, 1_420_000, 1_340_000, 1_610_000, 1_520_000, 1_830_000, 1_730_000,
                2_080_000, 1_960_000, 2_500_000, 2_400_000, 2_900_000, 2_780_000);
        long old = 1_250_000 + WICK;
        assertFalse(prices(minutes(bars)).contains(old));
        Pivots found = minutes(busy(bars, old, 5_000));
        assertTrue(prices(found).contains(old), prices(found).toString());
        assertEquals(old, found.levels().getFirst().price(), "and it is the strongest");
    }

    @Test
    void sharesOfYearsAgoDoNotMoveALevelOfTheLastYear() {
        // The same high three times: once more than a year ago with a hundred times the shares.
        List<Bar> days = new ArrayList<>(path(50, 1_000_000, 1_202_000, 1_000_000, 1_150_000, 1_000_000, 1_100_000));
        days.addAll(path(50, 1_100_000, 1_000_000, 1_200_000, 1_000_000, 1_120_000, 1_050_000));
        List<Long> found = prices(Pivots.ofDays(busy(days, 1_202_000 + WICK, 10_000)));
        assertTrue(found.contains(1_200_000L + WICK), found.toString());
        assertFalse(found.contains(1_202_000L + WICK), found.toString());
    }

    @Test
    void noTwoLevelsAreCloseToEachOther() {
        for (int seed = 0; seed < 50; seed++) {
            Random random = new Random(seed);
            List<Bar> bars = new ArrayList<>();
            long price = 1_000_000;
            for (int i = 0; i < 2_000; i++) {
                long close = Math.max(1_000, Math.round(price * (1 + random.nextGaussian() * 0.01)));
                bars.add(Bar.of(i * 60L, price, Math.round(Math.max(price, close) * 1.003), Math.round(Math.min(price, close) * 0.997), close, 1 + random.nextInt(1_000)));
                price = close;
            }
            Pivots found = minutes(bars);
            long last = price;
            assertTrue(found.levels().stream().filter(l -> l.price() > last).count() <= Pivots.EACH_SIDE);
            assertTrue(found.levels().stream().filter(l -> l.price() <= last).count() <= Pivots.EACH_SIDE);
            assertTrue(found.levels().size() < 2 || found.levels().getFirst().strength() >= found.levels().getLast().strength(), "the strongest is first");
            assertApart(found, "with " + seed);
            assertApart(Pivots.ofDays(bars), "over all years with " + seed);
            for (Level l : found.levels()) {
                assertTrue(bars.stream().anyMatch(b -> b.high() == l.price() || b.low() == l.price()), "a price that no candle had");
            }
        }
    }

    private static void assertApart(Pivots found, String where) {
        List<Long> prices = prices(found);
        for (int i = 1; i < prices.size(); i++) {
            assertTrue(prices.get(i) - prices.get(i - 1) > found.apart() * prices.get(i), prices.get(i - 1) + " and " + prices.get(i) + " " + where);
        }
    }

    @Test
    void whereThePriceStoppedManyTimesCountsMoreThanNewerTurns() {
        // On the way up it stops at seven prices, and only the newest five below the last one get a level.
        List<Long> once = prices(minutes(path(6, 1_000_000, 1_100_000, 1_040_000, 1_250_000, 1_180_000, 1_420_000, 1_340_000, 1_610_000, 1_520_000, 1_830_000, 1_730_000,
                2_080_000, 1_960_000, 2_500_000, 2_400_000, 2_900_000, 2_780_000)));
        assertFalse(once.contains(1_250_000L + WICK), once.toString());
        List<Long> often = prices(minutes(path(6, 1_000_000, 1_100_000, 1_040_000, 1_250_000, 1_180_000, 1_250_000, 1_180_000, 1_250_000, 1_180_000,
                1_250_000, 1_180_000, 1_420_000, 1_340_000, 1_610_000, 1_520_000, 1_830_000, 1_730_000, 2_080_000, 1_960_000, 2_500_000, 2_400_000, 2_900_000, 2_780_000)));
        assertTrue(often.contains(1_250_000L + WICK), often.toString());
    }

    @Test
    void tenTimesThePriceHasTheSameLevels() {
        long[] corners = {100_000, 90_000, 120_000, 105_000, 140_000, 128_000};
        List<Bar> cheap = path(10, corners);
        List<Bar> dear = cheap.stream().map(b -> Bar.of(b.time(), b.open() * 10, b.high() * 10, b.low() * 10, b.close() * 10, b.volume())).toList();
        assertEquals(prices(minutes(cheap)).stream().map(p -> p * 10).toList(), prices(minutes(dear)));
    }

    @Test
    void theLevelsOfADayGoBackToTheBeginning() {
        // It began at $130, fell to $2 within a year, and has stayed between $2 and $3 for six years.
        long[] corners = new long[152];
        corners[0] = 1_300_000;
        for (int i = 1; i < corners.length; i++) {
            corners[i] = i % 2 == 1 ? 20_000 + i % 5 * 300 : 30_000 - i % 7 * 300;
        }
        List<Bar> days = new ArrayList<>(path(250, 1_300_000, 500_000, 800_000, corners[1]).stream().toList());
        days.addAll(path(10, Arrays.copyOfRange(corners, 1, corners.length)));
        Pivots all = Pivots.ofDays(days);
        assertEquals(1_300_000 + WICK, prices(all).getLast(), "where it began is its highest price");
        assertTrue(prices(all).contains(500_000L - WICK) && prices(all).contains(800_000L + WICK), prices(all).toString());
        List<Bar> lastYear = days.subList(days.size() - 250, days.size());
        assertTrue(prices(all).containsAll(prices(Pivots.of(Timeframe.DAY, lastYear))), "those of the last year are as close together as without the others");
        assertTrue(all.levels().stream().allMatch(l -> l.name().equals("PIVOT 1D")));
    }

    @Test
    void whatIsMarkedAlreadyIsLeftOut() {
        Pivots found = pivots(0.1, Timeframe.DAY, 1_000, 2_000, 3_000);
        assertEquals(List.of(), prices(found.without(List.of(1_010L, 2_050L, 2_990L))));
        assertEquals(List.of(2_000L), prices(found.without(List.of(1_000L, 2_500L, 3_000L))));
    }

    @Test
    void candlesWithALevelInTheSameAreaShareItAtThePriceOfTheFirst() {
        Pivots days = new Pivots(List.of(level(1_000_000, 0.3, Timeframe.DAY), level(1_200_000, 0.2, Timeframe.DAY)), 0.05);
        Pivots minutes = new Pivots(List.of(level(1_202_000, 0.04, Timeframe.M5), level(1_180_000, 0.03, Timeframe.M5), level(1_210_000, 0.02, Timeframe.M5)), 0.004);
        Pivots all = Pivots.join(List.of(days, minutes, Pivots.NONE, minutes));
        assertEquals(List.of(level(1_000_000, 0.3, Timeframe.DAY), level(1_200_000, 0.2, Timeframe.DAY, Timeframe.M5),
                level(1_180_000, 0.03, Timeframe.M5), level(1_210_000, 0.02, Timeframe.M5)), all.levels());
        assertEquals("PIVOT 1D, 5m", all.levels().get(1).name());
        assertEquals(0.004, all.apart());
        assertEquals(Pivots.NONE, Pivots.join(List.of(Pivots.NONE)));
    }

    @Test
    void tooFewCandlesOrNoMoveAtAllHaveNone() {
        assertEquals(Pivots.NONE, minutes(List.of()));
        assertEquals(Pivots.NONE, Pivots.ofDays(List.of()));
        assertEquals(Pivots.NONE, minutes(path(4, 1_000_000, 900_000, 1_200_000)));
        List<Bar> flat = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            flat.add(Bar.of(i * 60L, 500, 500, 500, 500, 1));
        }
        assertEquals(Pivots.NONE, minutes(flat));
    }
}
