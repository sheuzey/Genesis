package com.heuzey.genesis.feed;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * What a feed covers, and when.
 *
 * @param label      always shown next to the tape
 * @param closed     shown instead when the feed is outside its hours
 * @param opens      market time, or null if the feed never closes
 */
public record FeedInfo(String label, String closed, LocalTime opens, LocalTime closes) {

    public static final ZoneId MARKET = ZoneId.of("America/New_York");

    public static final FeedInfo IEX = new FeedInfo("IEX only", "IEX closed", LocalTime.of(8, 0), LocalTime.of(17, 0));
    public static final FeedInfo SIP = new FeedInfo("All exchanges", "Market closed", LocalTime.of(4, 0), LocalTime.of(20, 0));
    public static final FeedInfo TEST = new FeedInfo("TEST DATA", "", null, null);
    public static final FeedInfo REPLAY = new FeedInfo("SIMULATED", "", null, null);

    /** Whether its quotes are the best bid and ask of the whole market, and not only of one exchange. */
    public boolean hasEveryExchange() {
        return equals(SIP);
    }

    /** Whether each trade of a stock comes, wherever it took place. */
    public boolean hasEveryTrade() {
        return hasEveryExchange() || equals(REPLAY);
    }

    /** False for test and made-up data, which must never look like the market. */
    public boolean isReal() {
        return opens != null;
    }

    public static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    /** Weekends and hours only. Holidays and early closes need Schwab's market hours call. */
    public boolean isOpen(Instant now) {
        if (opens == null) {
            return true;
        }
        ZonedDateTime t = now.atZone(MARKET);
        return !isWeekend(t.toLocalDate()) && !t.toLocalTime().isBefore(opens) && t.toLocalTime().isBefore(closes);
    }
}
