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
        for (Study s : List.of(Study.VOLUME, Study.VWAP, Study.MACD, Study.ema(9), Study.ema(200))) {
            assertEquals(s, Study.of(s.label()));
        }
        for (String bad : List.of("", "EMA", "EMA 0", "EMA 1", "EMA 501", "EMA x", "RSI")) {
            assertNull(Study.of(bad), bad);
        }
    }
}
