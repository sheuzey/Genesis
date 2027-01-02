package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IndicatorsTest {

    private static final long MONDAY = Instant.parse("2026-01-05T14:30:00Z").getEpochSecond();

    private static Bar bar(long time, long price, long volume) {
        return Bar.of(time, price, price, price, price, volume);
    }

    private static List<ChartRow> rows(List<Study> studies, List<Bar> bars) {
        return new Indicators(new ChartSetup(Timeframe.M1, studies)).add(bars);
    }

    @Test
    void anAverageStartsOnceItHasSeenItsLength() {
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            bars.add(bar(MONDAY + i * 60, (i + 1) * 10, 1));
        }
        List<ChartRow> rows = rows(List.of(Study.ema(3)), bars);
        assertTrue(Double.isNaN(rows.get(1).values()[0]));
        // Half of the way to each new price: 10, 15, 22.5, 31.25, 40.625.
        assertEquals(22.5, rows.get(2).values()[0]);
        assertEquals(40.625, rows.get(4).values()[0]);
    }

    @Test
    void theVwapWeighsBySharesAndStartsOverEachDay() {
        long tuesday = MONDAY + 86_400;
        List<ChartRow> rows = rows(List.of(Study.VWAP), List.of(bar(MONDAY, 100, 300), bar(MONDAY + 60, 200, 100), bar(tuesday, 50, 10)));
        assertEquals(125, rows.get(1).values()[0]);
        assertEquals(50, rows.get(2).values()[0]);
        // Joined candles keep what was traded at which price, so every timeframe shows the same.
        List<Bar> joined = Timeframe.M5.join(List.of(bar(MONDAY, 100, 300), bar(MONDAY + 60, 200, 100)));
        assertEquals(125, rows(List.of(Study.VWAP), joined).getFirst().values()[0]);
        assertTrue(Double.isNaN(new Indicators(new ChartSetup(Timeframe.DAY, List.of(Study.VWAP))).add(joined).getFirst().values()[0]));
    }

    @Test
    void theMacdIsTheGapBetweenTwoAverages() {
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            bars.add(bar(MONDAY + i * 60, 1_000 + i * i, 1));
        }
        List<ChartRow> macd = rows(List.of(Study.MACD), bars);
        List<ChartRow> parts = rows(List.of(Study.ema(12), Study.ema(26)), bars);
        assertTrue(Double.isNaN(macd.get(24).values()[0]));
        assertEquals(parts.get(59).values()[0] - parts.get(59).values()[1], macd.get(59).values()[0], 1e-9);
        // The signal needs nine of those.
        assertTrue(Double.isNaN(macd.get(32).values()[1]));
        double signal = 0;
        for (int i = 25; i < 60; i++) {
            double value = macd.get(i).values()[0];
            signal = i == 25 ? value : signal + (value - signal) * 0.2;
        }
        assertEquals(signal, macd.get(59).values()[1], 1e-9);
    }

    @Test
    void goingOnFromACopyLeavesTheFirstOneAlone() {
        List<Study> studies = Study.DEFAULT;
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            bars.add(bar(MONDAY + i * 60, 1_000 + (i * 37) % 50, 1 + i));
        }
        Indicators first = new Indicators(new ChartSetup(Timeframe.M1, studies));
        first.add(bars.subList(0, 50));
        first.copy().add(List.of(bar(MONDAY + 50 * 60, 9_999, 9_999)));
        assertEquals(rows(studies, bars).subList(50, 80), first.copy().add(bars.subList(50, 80)));
    }

    @Test
    void studiesAreSavedByName() {
        for (Study s : List.of(Study.VOLUME, Study.VWAP, Study.MACD, Study.HALT_BANDS, Study.PIVOTS, Study.ema(9), Study.ema(200))) {
            assertEquals(s, Study.of(s.label()));
        }
        for (String bad : List.of("", "EMA", "EMA 0", "EMA 1", "EMA 501", "EMA x", "RSI")) {
            assertNull(Study.of(bad), bad);
        }
    }

    // The halt bands. In units of $0.0001, so 100_000 is $10.

    private static final long FRIDAY = MONDAY - 3 * 86_400;

    /** The bands of Monday's candles, as "up down", with "≈" if they are worked out. Friday closed at the first price. */
    private static List<String> bands(Timeframe size, long friday, List<Bar> monday, Limits... sent) {
        Indicators i = new Indicators(new ChartSetup(size, List.of(Study.HALT_BANDS)));
        List<ChartRow> before = i.add(List.of(bar(FRIDAY, friday, 100)));
        // Nobody knows the closing price from before that.
        assertTrue(Double.isNaN(before.getFirst().values()[0]));
        return i.copy().add(monday, List.of(sent)).stream().map(ChartRow::values)
                .map(v -> Double.isNaN(v[0]) ? "none" : (v[2] > 0 ? "≈" : "") + Math.round(v[0]) + " " + Math.round(v[1])).toList();
    }

    @Test
    void theHaltBandsFollowTheAverageOfFiveMinutesInStepsOfOnePercent() {
        List<Bar> bars = List.of(bar(MONDAY - 600, 99_000, 100), bar(MONDAY, 100_000, 100), bar(MONDAY + 60, 100_500, 100), bar(MONDAY + 120, 105_500, 100),
                // Without a trade for five minutes only the new one counts.
                bar(MONDAY + 480, 120_000, 100), bar(MONDAY + 390 * 60, 120_000, 100));
        assertEquals(List.of("none", "≈110000 90000", "≈110000 90000", "≈112200 91800", "≈132000 108000", "none"), bands(Timeframe.M1, 100_000, bars));
        // Larger candles only have their closing price, and a day has no use for any.
        assertEquals(List.of("≈110000 90000"), bands(Timeframe.H1, 100_000, List.of(bar(MONDAY - 1_800, 100_000, 100))));
        assertEquals(List.of("none"), bands(Timeframe.DAY, 100_000, List.of(bar(MONDAY, 100_000, 100))));
    }

    @Test
    void theClosingPriceOfTheDayBeforeDecidesHowFarTheHaltBandsAre() {
        long late = MONDAY + 365 * 60;
        assertEquals(List.of("≈48000 32000", "≈56000 24000"), bands(Timeframe.M1, 30_000, List.of(bar(late - 60, 40_000, 100), bar(late, 40_000, 100))));
        assertEquals(List.of("≈44000 36000", "≈44000 36000"), bands(Timeframe.M1, 30_100, List.of(bar(late - 60, 40_000, 100), bar(late, 40_000, 100))));
        assertEquals(List.of("≈7500 4500"), bands(Timeframe.M1, 7_400, List.of(bar(MONDAY, 6_000, 100))));
        assertEquals(List.of("≈2100 300"), bands(Timeframe.M1, 7_400, List.of(bar(MONDAY, 1_200, 100))));
    }

    @Test
    void theBandsOfTheExchangesComeFirstAndCorrectTheRestOfTheDay() {
        List<Bar> bars = List.of(bar(MONDAY, 100_000, 100), bar(MONDAY + 60, 100_000, 100), bar(MONDAY + 120, 100_000, 100), bar(MONDAY + 180, 100_000, 100));
        // A large company: 5% around $10.20.
        assertEquals(List.of("≈105000 95000", "107100 96900", "107100 96900", "≈105000 95000"),
                bands(Timeframe.M1, 100_000, bars, new Limits(MONDAY + 70, MONDAY + 130, 107_100, 96_900)));
        // One that never changes again applies to all that follow.
        assertEquals("107100 96900", bands(Timeframe.M1, 100_000, bars, new Limits(MONDAY + 70, Long.MAX_VALUE, 107_100, 96_900)).getLast());
        // They are doubled late in the day, so those do not tell the percentage.
        long late = MONDAY + 370 * 60;
        assertEquals("≈110000 90000", bands(Timeframe.M1, 100_000, List.of(bars.getFirst(), bar(late, 100_000, 100)),
                new Limits(late, Long.MAX_VALUE, 120_000, 80_000)).getFirst());
    }
}
