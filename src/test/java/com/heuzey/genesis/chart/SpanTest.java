package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.MarketHours;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpanTest {

    @Test
    void eachTimeframeHasItsOwnChoices() {
        assertEquals(List.of("1 day", "2 days", "3 days", "5 days", "10 days", "20 days", "30 days"), labels(Timeframe.M1));
        assertEquals("90 days", labels(Timeframe.M5).getLast());
        assertEquals(List.of("3 months", "6 months", "1 year", "2 years", "5 years", "10 years", "20 years", "All"), labels(Timeframe.DAY));
        for (Timeframe t : Timeframe.values()) {
            assertTrue(Span.choices(t).contains(Span.usual(t)), t.label());
        }
    }

    private static List<String> labels(Timeframe t) {
        return Span.choices(t).stream().map(Span::label).toList();
    }

    @Test
    void enoughIsReadForAllDaysWithHolidays() {
        // The longest breaks: around Christmas and New Year, with the weekends.
        for (LocalDate today = LocalDate.of(2025, 11, 20); today.isBefore(LocalDate.of(2026, 2, 28)); today = today.plusDays(1)) {
            for (Span s : List.of(Span.DAYS_1, Span.DAYS_2, Span.DAYS_3, Span.DAYS_5, Span.DAYS_10, Span.DAYS_20, Span.DAYS_30)) {
                int days = 0;
                for (LocalDate d = s.reading(today); d.isBefore(today); d = d.plusDays(1)) {
                    days += MarketHours.isClosed(d) ? 0 : 1;
                }
                assertTrue(days > s.days(), s.label() + " on " + today + ": " + days);
            }
        }
    }
}
