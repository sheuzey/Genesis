package com.heuzey.genesis.chart;

import java.time.LocalDate;
import java.util.List;

/** How far back a chart goes. It neither scrolls nor zooms out any further. */
public enum Span {

    DAYS_1("1 day", 1, 0), DAYS_2("2 days", 2, 0), DAYS_3("3 days", 3, 0), DAYS_5("5 days", 5, 0), DAYS_10("10 days", 10, 0), DAYS_20("20 days", 20, 0),
    DAYS_30("30 days", 30, 0), DAYS_90("90 days", 90, 0), DAYS_180("180 days", 180, 0), DAYS_360("360 days", 360, 0),
    MONTHS_3("3 months", 0, 3), MONTHS_6("6 months", 0, 6), YEARS_1("1 year", 0, 12), YEARS_2("2 years", 0, 24), YEARS_5("5 years", 0, 60),
    YEARS_10("10 years", 0, 120), YEARS_20("20 years", 0, 240), ALL("All", 0, 0);

    private final String label;
    /** Trading days, with today as one of them, or 0. */
    private final int days;
    private final int months;

    Span(String label, int days, int months) {
        this.label = label;
        this.days = days;
        this.months = months;
    }

    /** Those that the user can pick for candles of this size. The smallest ones only go back some weeks. */
    public static List<Span> choices(Timeframe t) {
        return List.of(values()).subList(t.isIntraday() ? 0 : MONTHS_3.ordinal(), 1 + (switch (t) {
            case S10 -> DAYS_1;
            case M1 -> DAYS_30;
            case M5 -> DAYS_90;
            case M15, M30 -> DAYS_180;
            case H1 -> DAYS_360;
            case DAY -> ALL;
        }).ordinal());
    }

    /** What a chart has until the user picks another one. */
    public static Span usual(Timeframe t) {
        return switch (t) {
            case S10 -> DAYS_1;
            case M1 -> DAYS_5;
            case M5 -> DAYS_10;
            case M15 -> DAYS_20;
            case M30 -> DAYS_30;
            case H1 -> DAYS_90;
            case DAY -> YEARS_1;
        };
    }

    public String label() {
        return label;
    }

    int days() {
        return days;
    }

    /**
     * From when on to read candles to have all of these days and one more, with weekends and holidays. Months do not matter
     * here, because all days come at once.
     */
    LocalDate reading(LocalDate today) {
        return today.minusDays(days * 7 / 5 + 6);
    }

    /** The first day of a span of months, or null for all there is. */
    LocalDate first(LocalDate today) {
        return months == 0 ? null : today.minusMonths(months);
    }
}
