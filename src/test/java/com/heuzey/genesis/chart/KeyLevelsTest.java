package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class KeyLevelsTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 1, 5);

    private static Bar bar(String time, long high, long low) {
        return Bar.of(Instant.parse(time).getEpochSecond(), low, high, low, high, 100);
    }

    @Test
    void preMarketEndsAtTheOpeningAndTheNightDoesNotCount() {
        List<Bar> today = List.of(bar("2026-01-05T06:00:00Z", 99, 1), bar("2026-01-05T09:00:00Z", 50, 40), bar("2026-01-05T14:29:00Z", 55, 45),
                bar("2026-01-05T14:30:00Z", 70, 30), bar("2026-01-05T20:59:00Z", 72, 60), bar("2026-01-05T21:00:00Z", 90, 20));
        List<Bar> before = List.of(bar("2026-01-01T05:00:00Z", 10, 9), bar("2026-01-02T05:00:00Z", 48, 41));
        KeyLevels levels = KeyLevels.of(MONDAY, today, before);
        assertEquals(new KeyLevels(55, 40, 72, 48, 41, 48), levels);
        assertEquals(List.of("PM HIGH", "PM LOW", "DAY HIGH", "PREV HIGH", "PREV LOW", "PREV CLOSE"), levels.all().stream().map(KeyLevels.Level::name).toList());
    }

    @Test
    void onlyWhatIsKnownIsShown() {
        KeyLevels levels = KeyLevels.of(MONDAY, List.of(bar("2026-01-05T09:00:00Z", 50, 40)), null);
        assertEquals(List.of(new KeyLevels.Level("PM HIGH", 50), new KeyLevels.Level("PM LOW", 40)), levels.all());
        // A Sunday has no pre-market.
        assertEquals(List.of(), KeyLevels.of(MONDAY.minusDays(1), List.of(bar("2026-01-04T15:00:00Z", 50, 40)), List.of()).all());
    }
}
