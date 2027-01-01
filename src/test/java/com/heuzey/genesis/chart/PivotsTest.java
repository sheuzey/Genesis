package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Pivots.Kind;
import com.heuzey.genesis.chart.Pivots.Level;
import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    private static List<Long> prices(List<Level> levels) {
        return levels.stream().map(Level::price).toList();
    }

    @Test
    void theHighTheLowAndTheTurnsAreAtTheEndsOfTheWicks() {
        Pivots found = Pivots.of(path(10, 1_000_000, 900_000, 1_200_000, 1_050_000, 1_400_000, 1_280_000));
        assertEquals(List.of(new Level(Kind.LOW, 900_000 - WICK), new Level(Kind.TURN, 1_050_000 - WICK), new Level(Kind.TURN, 1_200_000 + WICK),
                new Level(Kind.HIGH, 1_400_000 + WICK)), found.levels());
    }

    @Test
    void anAreaHasOneLevelAtItsHighestHigh() {
        // Three highs within 1%, and then the price falls away.
        Pivots found = Pivots.of(path(8, 1_000_000, 1_400_000, 1_100_000, 1_195_000, 1_120_000, 1_205_000, 1_110_000, 1_199_000, 900_000));
        List<Level> there = found.levels().stream().filter(l -> l.price() > 1_180_000 && l.price() < 1_220_000).toList();
        assertEquals(List.of(1_205_000L + WICK), prices(there));
    }

    @Test
    void noTwoLevelsAreCloseToEachOther() {
        for (int seed = 0; seed < 50; seed++) {
            Random random = new Random(seed);
            List<Bar> bars = new ArrayList<>();
            long price = 1_000_000;
            for (int i = 0; i < 2_000; i++) {
                long close = Math.max(1_000, Math.round(price * (1 + random.nextGaussian() * 0.01)));
                bars.add(Bar.of(i * 60L, price, Math.round(Math.max(price, close) * 1.003), Math.round(Math.min(price, close) * 0.997), close, 100));
                price = close;
            }
            Pivots found = Pivots.of(bars);
            long last = price;
            assertTrue(found.levels().stream().filter(l -> l.price() > last).count() <= Pivots.EACH_SIDE);
            assertTrue(found.levels().stream().filter(l -> l.price() <= last).count() <= Pivots.EACH_SIDE);
            for (int i = 1; i < found.levels().size(); i++) {
                long a = found.levels().get(i - 1).price();
                long b = found.levels().get(i).price();
                assertTrue(b - a > found.apart() * b, a + " and " + b + " with " + seed);
            }
            for (Level l : found.levels()) {
                assertTrue(bars.stream().anyMatch(b -> b.high() == l.price() || b.low() == l.price()), "a price that no candle had");
            }
        }
    }

    @Test
    void whereThePriceStoppedManyTimesCountsMoreThanNewerTurns() {
        // On the way up it stops at seven prices, and only the newest four get a level.
        List<Long> once = prices(Pivots.of(path(6, 1_000_000, 1_100_000, 1_040_000, 1_250_000, 1_180_000, 1_420_000, 1_340_000, 1_610_000, 1_520_000, 1_830_000, 1_730_000,
                2_080_000, 1_960_000, 2_500_000, 2_400_000)).levels());
        assertFalse(once.contains(1_250_000L + WICK), once.toString());
        List<Long> often = prices(Pivots.of(path(6, 1_000_000, 1_100_000, 1_040_000, 1_250_000, 1_180_000, 1_250_000, 1_180_000, 1_250_000, 1_180_000,
                1_250_000, 1_180_000, 1_420_000, 1_340_000, 1_610_000, 1_520_000, 1_830_000, 1_730_000, 2_080_000, 1_960_000, 2_500_000, 2_400_000)).levels());
        assertTrue(often.contains(1_250_000L + WICK), often.toString());
    }

    @Test
    void tenTimesThePriceHasTheSameLevels() {
        long[] corners = {100_000, 90_000, 120_000, 105_000, 140_000, 128_000};
        List<Bar> cheap = path(10, corners);
        List<Bar> dear = cheap.stream().map(b -> Bar.of(b.time(), b.open() * 10, b.high() * 10, b.low() * 10, b.close() * 10, b.volume())).toList();
        assertEquals(prices(Pivots.of(cheap).levels()).stream().map(p -> p * 10).toList(), prices(Pivots.of(dear).levels()));
    }

    @Test
    void theNewestCandleMovesTheHighAndTheLow() {
        Pivots found = Pivots.of(path(10, 1_000_000, 900_000, 1_200_000, 1_050_000, 1_400_000, 1_280_000));
        assertEquals(found, found.with(Bar.of(9_000, 1_280_000, 1_300_000, 1_270_000, 1_290_000, 1)));
        Pivots higher = found.with(Bar.of(9_000, 1_280_000, 1_500_000, 1_270_000, 1_290_000, 1));
        assertEquals(new Level(Kind.HIGH, 1_500_000), higher.levels().getLast());
        assertEquals(found.levels().subList(0, 3), higher.levels().subList(0, 3));
        // And the turn that is right next to it now is the same area.
        Pivots lower = new Pivots(List.of(new Level(Kind.LOW, 900), new Level(Kind.TURN, 1_000)), 0.05).with(Bar.of(3, 1_000, 1_000, 890, 900, 1));
        assertEquals(List.of(890L, 1_000L), prices(lower.levels()));
        assertEquals(List.of(new Level(Kind.LOW, 400)), new Pivots(List.of(new Level(Kind.LOW, 900), new Level(Kind.TURN, 410)), 0.05).with(Bar.of(3, 1_000, 1_000, 400, 900, 1)).levels());
    }

    @Test
    void whatIsMarkedAlreadyIsLeftOut() {
        Pivots found = new Pivots(List.of(new Level(Kind.LOW, 1_000), new Level(Kind.TURN, 2_000), new Level(Kind.HIGH, 3_000)), 0.1);
        assertEquals(List.of(1_000L, 3_000L), prices(found.without(List.of(1_010L, 2_050L, 2_990L))), "the high and the low stay unless it is exactly theirs");
        assertEquals(List.of(2_000L), prices(found.without(List.of(1_000L, 2_500L, 3_000L))));
    }

    @Test
    void chartsWithALevelInTheSameAreaShareIt() {
        Pivots days = new Pivots(List.of(new Level(Kind.LOW, 1_000_000), new Level(Kind.TURN, 1_200_000)), 0.05);
        Pivots minutes = new Pivots(List.of(new Level(Kind.TURN, 1_180_000), new Level(Kind.TURN, 1_202_000), new Level(Kind.HIGH, 1_210_000)), 0.004);
        List<KeyLevels.Level> all = Pivots.ofCharts(List.of(Map.entry(Timeframe.M5, minutes), Map.entry(Timeframe.DAY, days), Map.entry(Timeframe.M5, minutes)));
        assertEquals(List.of(new KeyLevels.Level("LOW 1D", 1_000_000), new KeyLevels.Level("PIVOT 1D, 5m", 1_200_000),
                new KeyLevels.Level("PIVOT 5m", 1_180_000), new KeyLevels.Level("HIGH 5m", 1_210_000)), all);
        assertEquals(List.of(), Pivots.ofCharts(List.of(Map.entry(Timeframe.DAY, Pivots.NONE))));
    }

    @Test
    void tooFewCandlesOrNoMoveAtAllHaveNone() {
        assertEquals(Pivots.NONE, Pivots.of(List.of()));
        assertEquals(Pivots.NONE, Pivots.of(path(4, 1_000_000, 900_000, 1_200_000)));
        List<Bar> flat = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            flat.add(Bar.of(i * 60L, 500, 500, 500, 500, 1));
        }
        assertEquals(Pivots.NONE, Pivots.of(flat));
    }
}
