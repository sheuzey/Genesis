package com.heuzey.genesis.feed;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * When regular hours begin and end, worked out from the calendar, so that it is also known for days long ago. All times are
 * in seconds since 1970. Only for showing prices: whether an order can fill is up to the hours that Schwab sends.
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

    /** The same as {@link #open} on a day without regular hours. */
    public static long close(LocalDate day) {
        return isClosed(day) ? open(day) : at(day, closesEarly(day) ? EARLY_CLOSE : CLOSE);
    }

    public static boolean isRegular(long time) {
        LocalDate day = date(time);
        return time >= open(day) && time < close(day);
    }

    /** Whether it is regular hours now, and something from that earlier moment is from the same day. */
    public static boolean isSameRegular(long earlier, long now) {
        return isRegular(now) && date(earlier).equals(date(now));
    }

    private static LocalDate date(long time) {
        return Instant.ofEpochSecond(time).atZone(FeedInfo.MARKET).toLocalDate();
    }

    /**
     * Weekends and holidays. Many stocks also trade then, such as on Sunday evening, but not in regular hours. The few days on
     * which the exchanges closed for another reason, such as a storm, are not known here.
     */
    public static boolean isClosed(LocalDate day) {
        int date = day.getDayOfMonth();
        boolean monday = day.getDayOfWeek() == DayOfWeek.MONDAY;
        return FeedInfo.isWeekend(day) || switch (day.getMonth()) {
            case JANUARY -> isObserved(day, 1) || monday && date >= 15 && date <= 21;
            case FEBRUARY -> monday && date >= 15 && date <= 21;
            case MARCH, APRIL -> day.equals(easter(day.getYear()).minusDays(2));
            case MAY -> monday && date >= 25;
            case JUNE -> day.getYear() >= 2022 && isObserved(day, 19);
            case JULY -> isObserved(day, 4);
            case SEPTEMBER -> monday && date <= 7;
            case NOVEMBER -> day.getDayOfWeek() == DayOfWeek.THURSDAY && date >= 22 && date <= 28;
            case DECEMBER -> isObserved(day, 25);
            default -> false;
        };
    }

    /** A holiday on a Saturday closes the Friday before, and one on a Sunday the Monday after. */
    private static boolean isObserved(LocalDate day, int holiday) {
        return switch (day.getDayOfMonth() - holiday) {
            case 0 -> true;
            case -1 -> day.getDayOfWeek() == DayOfWeek.FRIDAY;
            case 1 -> day.getDayOfWeek() == DayOfWeek.MONDAY;
            default -> false;
        };
    }

    /** Easter Sunday, by the usual formula for the Gregorian calendar. */
    private static LocalDate easter(int year) {
        int a = year % 19;
        int century = year / 100;
        int rest = year % 100;
        int moon = (19 * a + century - century / 4 - (century - (century + 8) / 25 + 1) / 3 + 15) % 30;
        int weekday = (32 + 2 * (century % 4) + 2 * (rest / 4) - moon - rest % 4) % 7;
        int days = moon + weekday - 7 * ((a + 11 * moon + 22 * weekday) / 451) + 114;
        return LocalDate.of(year, days / 31, days % 31 + 1);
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
