package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Zoom.Known;
import com.heuzey.genesis.chart.Zoom.View;
import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.heuzey.genesis.chart.Timeframe.*;
import static org.junit.jupiter.api.Assertions.*;

class ZoomTest {

    private static final long NOW = Instant.parse("2026-01-05T21:00:00Z").getEpochSecond();
    private static final long DAY_LONG = 86_400;
    private static final int WIDTH = 1_000;

    /** How far back each size goes, in days, and whether that is all. */
    private final Map<Timeframe, Integer> days = new EnumMap<>(Timeframe.class);
    private final Map<Timeframe, Boolean> complete = new EnumMap<>(Timeframe.class);
    private Timeframe now = M1;

    @BeforeEach
    void anOldStock() {
        read(M1, 5, false);
    }

    private void read(Timeframe t, int back, boolean all) {
        days.put(t, back);
        complete.put(t, all);
    }

    /** As on a stock that trades all the time. */
    private Known known(Timeframe t, View view) {
        if (!days.containsKey(t)) {
            return Known.unread(NOW - 20 * DAY_LONG);
        }
        long first = NOW - days.get(t) * DAY_LONG;
        double inView = (NOW - view.from()) / (double) DAY_LONG * 5 / 7 * t.perDay();
        return new Known(first, complete.get(t), inView, Math.max(0, (double) (first - view.from()) / (NOW - view.from())));
    }

    /** The chart shows this many days up to now. What comes next is read at once. */
    private Timeframe zoom(Timeframe chosen, double back) {
        View view = new View(NOW - Math.round(back * DAY_LONG), View.NEWEST, WIDTH);
        Timeframe next = Zoom.pick(chosen, now, view, false, t -> known(t, view));
        days.putIfAbsent(next, next.isIntraday() ? 180 : 11_000);
        complete.putIfAbsent(next, !next.isIntraday());
        // It may only be read as far as this chart needs.
        days.compute(next, (t, known) -> Math.max(known, (int) Math.ceil(back)));
        now = Zoom.pick(chosen, now, view, true, t -> known(t, view));
        assertEquals(next, now);
        assertEquals(now, Zoom.pick(chosen, now, view, false, t -> known(t, view)), "it stays with what it picked");
        return now;
    }

    @Test
    void candlesGrowWithTheZoomAndShrinkAgain() {
        assertEquals(M1, zoom(M1, 0.5));
        assertEquals(M1, zoom(M1, 1.4));
        assertEquals(M5, zoom(M1, 2));
        assertEquals(M15, zoom(M1, 20));
        assertEquals(H1, zoom(M1, 60));
        assertEquals(H4, zoom(M1, 300));
        assertEquals(DAY, zoom(M1, 1_000));
        assertEquals(WEEK, zoom(M1, 5_000));
        assertEquals(MONTH, zoom(M1, 11_000));
        assertEquals(WEEK, zoom(M1, 4_000));
        assertEquals(DAY, zoom(M1, 900));
        assertEquals(H4, zoom(M1, 200));
        assertEquals(M1, zoom(M1, 0.5));
    }

    @Test
    void theyAreNeverSmallerThanTheUserPicked() {
        now = DAY;
        read(DAY, 11_000, true);
        assertEquals(DAY, zoom(DAY, 1));
        assertEquals(DAY, zoom(DAY, 1_300));
        assertEquals(WEEK, zoom(DAY, 1_500));
        now = M30;
        read(M30, 90, false);
        assertEquals(M30, zoom(M30, 10));
        assertEquals(H1, zoom(M30, 60));
        // Who picks smaller ones never gets those of half an hour.
        now = M15;
        read(M15, 60, false);
        assertEquals(H1, zoom(M15, 30));
    }

    @Test
    void aChartAtTheLimitDoesNotGoBackAndForth() {
        assertEquals(M5, zoom(M1, 1.5));
        assertEquals(M5, zoom(M1, 1.4), "one minute would fit, but only just");
        assertEquals(M1, zoom(M1, 0.9));
    }

    @Test
    void farBackItDoesNotReadMillionsOfCandles() {
        read(DAY, 11_000, true);
        read(H1, 180, false);
        now = DAY;
        // Two days in 2016, and then two days half a year ago.
        View old = new View(NOW - 3_600 * DAY_LONG, NOW - 3_598 * DAY_LONG, WIDTH);
        assertEquals(H1, Zoom.pick(M1, DAY, old, false, t -> near(t, 2)));
        View recent = new View(NOW - 90 * DAY_LONG, NOW - 88 * DAY_LONG, WIDTH);
        assertEquals(M5, Zoom.pick(M1, DAY, recent, false, t -> near(t, 2)));
        // Those are not there yet, but the hours are already better than the days.
        assertEquals(H1, Zoom.pick(M1, DAY, recent, true, t -> near(t, 2)));
        assertEquals(DAY, Zoom.pick(M1, DAY, old, true, t -> near(t, 2)));
    }

    /** A view of some days, wherever it is. */
    private Known near(Timeframe t, int inView) {
        return days.containsKey(t) ? new Known(NOW - days.get(t) * DAY_LONG, complete.get(t), inView * t.perDay(), 0) : known(t, new View(NOW, NOW, WIDTH));
    }

    @Test
    void whereSmallCandlesEndLargerOnesGoOn() {
        now = H1;
        read(H1, 100, true);
        read(H4, 100, true);
        read(DAY, 11_000, true);
        View bit = new View(NOW - 105 * DAY_LONG, View.NEWEST, 5_000);
        assertEquals(H1, Zoom.pick(H1, H1, bit, false, t -> known(t, bit)), "a little space at the edge is no reason");
        View far = new View(NOW - 200 * DAY_LONG, View.NEWEST, 5_000);
        assertEquals(DAY, Zoom.pick(H1, H1, far, false, t -> known(t, far)));
        assertEquals(DAY, Zoom.pick(H1, DAY, bit, false, t -> known(t, bit)));
        assertFalse(Zoom.isWhole(H1, t -> known(t, far)));
        assertTrue(Zoom.isWhole(DAY, t -> known(t, far)));
        // A young stock has nothing older, in any size.
        read(DAY, 103, true);
        assertEquals(H1, Zoom.pick(H1, H1, far, false, t -> known(t, far)));
        assertEquals(H1, Zoom.pick(H1, DAY, far, false, t -> known(t, far)));
        assertTrue(Zoom.isWhole(H1, t -> known(t, far)));
    }

    @Test
    void theCandlesInViewAreCounted() {
        List<Bar> past = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            past.add(Bar.of(NOW + i * 60, 10, 12, 9, 11, 100));
        }
        Timeline all = new Timeline(M1, past.subList(0, 90), past.subList(90, 100));
        assertEquals(new Known(NOW, true, 60, 0), Known.of(all, true, new View(NOW + 40 * 60, View.NEWEST, WIDTH)));
        assertEquals(new Known(NOW, false, 20, 0), Known.of(all, false, new View(NOW + 40 * 60, NOW + 60 * 60, WIDTH)));
        // Three quarters of the view are before the first candle.
        assertEquals(new Known(NOW, false, 400, 0.75), Known.of(all, false, new View(NOW - 300 * 60, View.NEWEST, WIDTH)));
        // Nothing can be said without candles.
        assertEquals(M1, Zoom.pick(M1, M1, new View(NOW, View.NEWEST, WIDTH), false, t -> Known.unread(NOW)));
    }
}
