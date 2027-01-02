package com.heuzey.genesis.feed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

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

    @Test
    void whatIsFromTheDayBeforeIsNotFromTheseHours() {
        assertTrue(MarketHours.isSameRegular(at("2026-01-06T14:30:00Z"), at("2026-01-06T20:59:59Z")));
        assertFalse(MarketHours.isSameRegular(at("2026-01-06T20:59:00Z"), at("2026-01-06T21:00:00Z")), "after the close");
        assertFalse(MarketHours.isSameRegular(at("2026-01-05T20:59:00Z"), at("2026-01-06T13:00:00Z")), "the next pre-market");
        assertFalse(MarketHours.isSameRegular(at("2026-01-05T20:59:00Z"), at("2026-01-06T14:30:00Z")), "the next opening");
    }

    /** As the New York Stock Exchange announced them. */
    @ParameterizedTest
    @ValueSource(strings = {"2018-07-03", "2018-11-23", "2018-12-24", "2019-07-03", "2019-11-29", "2019-12-24", "2020-11-27", "2020-12-24", "2021-11-26", "2022-11-25",
            "2023-07-03", "2023-11-24", "2024-07-03", "2024-11-29", "2024-12-24", "2025-07-03", "2025-11-28", "2025-12-24", "2026-11-27", "2026-12-24"})
    void someDaysEndAtOne(String day) {
        assertEquals(MarketHours.open(LocalDate.parse(day)) + 3 * 3600 + 1800, MarketHours.close(LocalDate.parse(day)));
    }

    /** As the New York Stock Exchange announced them. New Year's Day 2022 was a Saturday, and that one is not moved. */
    @Test
    void holidaysHaveNoRegularHours() {
        assertEquals(List.of("2022-01-17", "2022-02-21", "2022-04-15", "2022-05-30", "2022-06-20", "2022-07-04", "2022-09-05", "2022-11-24", "2022-12-26"), holidays(2022));
        assertEquals(List.of("2024-01-01", "2024-01-15", "2024-02-19", "2024-03-29", "2024-05-27", "2024-06-19", "2024-07-04", "2024-09-02", "2024-11-28", "2024-12-25"),
                holidays(2024));
        assertEquals(List.of("2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25", "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25"),
                holidays(2026));
        assertEquals(List.of("2027-01-01", "2027-01-18", "2027-02-15", "2027-03-26", "2027-05-31", "2027-06-18", "2027-07-05", "2027-09-06", "2027-11-25", "2027-12-24"),
                holidays(2027));
        assertEquals(MarketHours.open(LocalDate.parse("2026-12-25")), MarketHours.close(LocalDate.parse("2026-12-25")));
        assertFalse(MarketHours.isRegular(at("2026-12-25T17:00:00Z")));
    }

    private static List<String> holidays(int year) {
        return LocalDate.of(year, 1, 1).datesUntil(LocalDate.of(year + 1, 1, 1)).filter(d -> !FeedInfo.isWeekend(d)).filter(MarketHours::isClosed).map(LocalDate::toString).toList();
    }

    @Test
    void allOtherDaysEndAtFour() {
        long early = LocalDate.parse("2018-01-01").datesUntil(LocalDate.parse("2027-01-01")).filter(d -> !FeedInfo.isWeekend(d)).filter(MarketHours::closesEarly).count();
        assertEquals(20, early);
    }
}
