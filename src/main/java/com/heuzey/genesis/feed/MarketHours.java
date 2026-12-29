package com.heuzey.genesis.feed;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * When regular hours begin and end, worked out from the calendar, so that it is also known for days long ago. All times are
 * in seconds since 1970. Holidays are missing, because there are no prices on them. Only for showing prices: whether an
 * order can fill is up to the hours that Schwab sends.
 */
public final class MarketHours {

    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private static final LocalTime CLOSE = LocalTime.of(16, 0);
    private static final LocalTime EARLY_CLOSE = LocalTime.of(13, 0);

    private MarketHours() {
    }

    public static long open(LocalDate day) {
        return at(day, OPEN);
    }

    public static long close(LocalDate day) {
        return at(day, closesEarly(day) ? EARLY_CLOSE : CLOSE);
    }

    public static boolean isRegular(long time) {
        LocalDate day = Instant.ofEpochSecond(time).atZone(FeedInfo.MARKET).toLocalDate();
        return !FeedInfo.isWeekend(day) && time >= open(day) && time < close(day);
    }

    /** The day after Thanksgiving, and the days before July 4 and Christmas unless those are on a weekend or a Monday. */
    static boolean closesEarly(LocalDate day) {
        int date = day.getDayOfMonth();
        DayOfWeek weekday = day.getDayOfWeek();
        return switch (day.getMonth()) {
            case NOVEMBER -> weekday == DayOfWeek.FRIDAY && date >= 23 && date <= 29;
            case JULY -> date == 3 && weekday.compareTo(DayOfWeek.FRIDAY) < 0;
            case DECEMBER -> date == 24 && weekday.compareTo(DayOfWeek.FRIDAY) < 0;
            default -> false;
        };
    }

    private static long at(LocalDate day, LocalTime time) {
        return day.atTime(time).atZone(FeedInfo.MARKET).toEpochSecond();
    }
}
