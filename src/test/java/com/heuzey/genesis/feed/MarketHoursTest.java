package com.heuzey.genesis.feed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class MarketHoursTest {

    private static long at(String time) {
        return Instant.parse(time).getEpochSecond();
    }

    @Test
    void regularHoursFollowNewYorkInSummerAndWinter() {
        assertEquals(at("2026-01-05T14:30:00Z"), MarketHours.open(LocalDate.parse("2026-01-05")));
        assertEquals(at("2026-07-06T13:30:00Z"), MarketHours.open(LocalDate.parse("2026-07-06")));
        assertEquals(at("2026-07-06T20:00:00Z"), MarketHours.close(LocalDate.parse("2026-07-06")));
        assertFalse(MarketHours.isRegular(at("2026-01-05T14:29:59Z")));
        assertTrue(MarketHours.isRegular(at("2026-01-05T14:30:00Z")));
        assertTrue(MarketHours.isRegular(at("2026-01-05T20:59:59Z")));
        assertFalse(MarketHours.isRegular(at("2026-01-05T21:00:00Z")));
        assertFalse(MarketHours.isRegular(at("2026-01-03T17:00:00Z")), "a Saturday");
    }

    /** As the New York Stock Exchange announced them. */
    @ParameterizedTest
    @ValueSource(strings = {"2018-07-03", "2018-11-23", "2018-12-24", "2019-07-03", "2019-11-29", "2019-12-24", "2020-11-27", "2020-12-24", "2021-11-26", "2022-11-25",
            "2023-07-03", "2023-11-24", "2024-07-03", "2024-11-29", "2024-12-24", "2025-07-03", "2025-11-28", "2025-12-24", "2026-11-27", "2026-12-24"})
    void someDaysEndAtOne(String day) {
        assertEquals(MarketHours.open(LocalDate.parse(day)) + 3 * 3600 + 1800, MarketHours.close(LocalDate.parse(day)));
    }

    @Test
    void allOtherDaysEndAtFour() {
        long early = LocalDate.parse("2018-01-01").datesUntil(LocalDate.parse("2027-01-01")).filter(d -> !FeedInfo.isWeekend(d)).filter(MarketHours::closesEarly).count();
        assertEquals(20, early);
    }
}
