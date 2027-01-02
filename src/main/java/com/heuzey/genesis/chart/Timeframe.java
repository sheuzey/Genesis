package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.PriceHistory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** How much time one candle covers. From the smallest to the largest. */
public enum Timeframe {

    /** Only of today, and made from the trades. */
    S10("10s", DayTrades.SECONDS), M1("1m", 60), M5("5m", 300), M15("15m", 900), M30("30m", 1_800), H1("1h", 3_600), DAY("1D", 86_400);

    /** From 4 AM to 8 PM, in seconds. */
    private static final long DAY_BEGINS = 4 * 3600;
    private static final long DAY_LASTS = 16 * 3600;

    private final String label;
    private final int seconds;

    Timeframe(String label, int seconds) {
        this.label = label;
        this.seconds = seconds;
    }

    /** The default if the label is unknown. */
    public static Timeframe of(String label) {
        for (Timeframe t : values()) {
            if (t.label.equals(label)) {
                return t;
            }
        }
        return M1;
    }

    public String label() {
        return label;
    }

    /** Whether a candle is only a part of a day. */
    public boolean isIntraday() {
        return this != DAY;
    }

    /** How long a candle lasts. */
    long seconds() {
        return seconds;
    }

    /** When the candle that holds this moment began. Both are in seconds since 1970. */
    public long start(long time) {
        return this == DAY ? midnight(date(time)) : Math.floorDiv(time, seconds()) * seconds();
    }

    /** When regular hours begin and end within a candle, each from 0 to 1. Both are the same if none of it is in them. */
    public record Regular(double from, double to) {

        private static final Regular ALL = new Regular(0, 1);
    }

    /** @param start when the candle began. One of a day or more has nothing else, because it is made from regular hours */
    public Regular regular(long start) {
        if (!isIntraday()) {
            return Regular.ALL;
        }
        LocalDate day = date(start);
        return new Regular(Math.clamp((MarketHours.open(day) - start) / (double) seconds(), 0, 1),
                Math.clamp((MarketHours.close(day) - start) / (double) seconds(), 0, 1));
    }

    /** How much of its candle has passed at this moment, from 0 to 1. A day counts from the first trades to the last. */
    double part(long time) {
        return this == DAY ? Math.clamp((time - midnight(date(time)) - DAY_BEGINS) / (double) DAY_LASTS, 0, 1)
                : Math.min(1, (time - start(time)) / (double) seconds());
    }

    /** The moment when this much of the candle has passed. */
    long within(long start, double part) {
        return part <= 0 ? start : start + (this == DAY ? DAY_BEGINS + Math.round(part * DAY_LASTS) : Math.round(part * seconds()));
    }

    /** Candles from this day up to now, or all of them if they are of a day. They can be smaller than wanted, so {@link #join} them. */
    PriceHistory.Read read(PriceHistory history, String symbol, LocalDate from) throws Exception {
        return this == DAY ? new PriceHistory.Read(history.days(symbol), true) : history.read(symbol, Math.min(seconds / 60, 30), Instant.ofEpochSecond(midnight(from)));
    }

    /** The next candles before this moment, or none at the beginning. Join them too. */
    List<Bar> readOlder(PriceHistory history, String symbol, long before) throws Exception {
        // All days come at once.
        return this == DAY ? List.of() : history.older().older(symbol, seconds / 60, Instant.ofEpochSecond(before));
    }

    /** Puts smaller candles together. */
    List<Bar> join(Iterable<Bar> parts) {
        List<Bar> result = new ArrayList<>();
        for (Bar part : parts) {
            Bar b = part.at(start(part.time()));
            if (!result.isEmpty() && result.getLast().time() == b.time()) {
                result.set(result.size() - 1, result.getLast().then(b));
            } else {
                result.add(b);
            }
        }
        return result;
    }

    static LocalDate date(long time) {
        return Instant.ofEpochSecond(time).atZone(FeedInfo.MARKET).toLocalDate();
    }

    static long midnight(LocalDate date) {
        return date.atStartOfDay(FeedInfo.MARKET).toEpochSecond();
    }
}
