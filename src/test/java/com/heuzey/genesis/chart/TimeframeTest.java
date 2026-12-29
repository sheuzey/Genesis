package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Timeframe.Regular;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static com.heuzey.genesis.chart.Timeframe.*;
import static com.heuzey.genesis.feed.FeedInfo.MARKET;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TimeframeTest {

    private static final Regular ALL = new Regular(0, 1);
    private static final Regular BEFORE = new Regular(1, 1);
    private static final Regular AFTER = new Regular(0, 0);

    /** @param time in New York */
    private static Regular regular(Timeframe size, String time) {
        return size.regular(LocalDateTime.parse(time).atZone(MARKET).toEpochSecond());
    }

    @Test
    void aCandleIsBeforeInOrAfterRegularHours() {
        assertEquals(BEFORE, regular(M1, "2026-12-29T09:29"));
        assertEquals(ALL, regular(M1, "2026-12-29T09:30"));
        assertEquals(ALL, regular(M1, "2026-12-29T15:59"));
        assertEquals(AFTER, regular(M1, "2026-12-29T16:00"));
        assertEquals(BEFORE, regular(M30, "2026-07-01T09:00"));
        assertEquals(ALL, regular(M30, "2026-07-01T09:30"));
    }

    @Test
    void theOpenCanBeInTheMiddleOfALargeCandle() {
        assertEquals(new Regular(0.5, 1), regular(H1, "2026-12-29T09:00"));
        assertEquals(new Regular(0.375, 1), regular(H4, "2026-12-29T08:00"));
        assertEquals(AFTER, regular(H4, "2026-12-29T16:00"));
    }

    @Test
    void onAShortDayTheAfternoonIsAfterHours() {
        assertEquals(ALL, regular(M5, "2026-12-24T12:55"));
        assertEquals(AFTER, regular(M5, "2026-12-24T13:00"));
        assertEquals(new Regular(0, 0.25), regular(H4, "2026-12-24T12:00"));
    }

    @Test
    void nothingIsRegularOnAWeekendOrHoliday() {
        for (String day : List.of("2026-12-25", "2026-12-26", "2026-12-27")) {
            for (String time : List.of("08:00", "09:00", "12:00", "16:00")) {
                for (Timeframe size : List.of(M1, M30, H1, H4)) {
                    Regular r = regular(size, day + "T" + time);
                    assertEquals(r.from(), r.to(), day + " " + time + " " + size);
                }
            }
        }
    }

    @Test
    void daysAndMoreAreAllRegular() {
        assertEquals(ALL, regular(DAY, "2026-12-29T00:00"));
        assertEquals(ALL, regular(WEEK, "2026-12-28T00:00"));
        assertEquals(ALL, regular(MONTH, "2026-12-01T00:00"));
    }
}
