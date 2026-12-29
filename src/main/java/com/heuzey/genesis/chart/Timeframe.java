package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.PriceHistory;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/** How much time one candle covers. From the smallest to the largest. */
public enum Timeframe {

    M1("1m", "1-minute", 1, 5), M5("5m", "5-minute", 5, 20), M15("15m", "15-minute", 15, 60), M30("30m", "30-minute", 30, 90),
    H1("1h", "1-hour", 60, 180), H4("4h", "4-hour", 240, 0), DAY("1D", "Daily", 0, 0), WEEK("1W", "Weekly", 0, 0), MONTH("1M", "Monthly", 0, 0);

    /** Those that the user can pick. A chart only shows the others while it is zoomed out, see {@link Zoom}. */
    public static final List<Timeframe> CHOICES = List.of(M1, M5, M15, M30, H1, DAY);

    /** From 4 AM to 8 PM, in seconds. */
    private static final long DAY_BEGINS = 4 * 3600;
    private static final long DAY_LASTS = 16 * 3600;

    private final String label;
    private final String words;
    private final int minutes;
    /** How many calendar days the chart has at first. Older ones follow when the user looks for them. */
    private final int lookBack;

    Timeframe(String label, String words, int minutes, int lookBack) {
        this.label = label;
        this.words = words;
        this.minutes = minutes;
        this.lookBack = lookBack;
    }

    /** The default if the label is unknown. */
    public static Timeframe of(String label) {
        for (Timeframe t : CHOICES) {
            if (t.label.equals(label)) {
                return t;
            }
        }
        return M1;
    }

    public String label() {
        return label;
    }

    /** For the page, such as "Weekly candles". */
    public String words() {
        return words + " candles";
    }

    /** Whether a candle is only a part of a day. */
    public boolean isIntraday() {
        return minutes > 0;
    }

    /** Which candles these are put together from. Most come from the price history as they are. */
    Timeframe source() {
        return switch (this) {
            case H4 -> H1;
            case WEEK, MONTH -> DAY;
            default -> this;
        };
    }

    /** About how many there are for each trading day, if the stock trades all the time. */
    double perDay() {
        return switch (this) {
            case DAY -> 1;
            case WEEK -> 1 / 5.0;
            case MONTH -> 1 / 21.0;
            default -> DAY_LASTS / (minutes * 60.0);
        };
    }

    /** For a month it is only about right. */
    long seconds() {
        return switch (this) {
            case DAY -> 86_400;
            case WEEK -> 7 * 86_400;
            case MONTH -> 30 * 86_400;
            default -> minutes * 60L;
        };
    }

    /** When the candle that holds this moment began. Both are in seconds since 1970. */
    long start(long time) {
        return switch (this) {
            case DAY -> midnight(date(time));
            case WEEK -> midnight(date(time).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
            case MONTH -> midnight(date(time).withDayOfMonth(1));
            // From 4 AM in New York, in summer and winter.
            case H4 -> {
                long midnight = midnight(date(time));
                yield midnight + (time - midnight) / seconds() * seconds();
            }
            default -> Math.floorDiv(time, seconds()) * seconds();
        };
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

    /** Where the first candles begin, in seconds. */
    long first(LocalDate today) {
        return midnight(today.minusDays(lookBack));
    }

    /** Candles from well before this day up to now. They can be smaller than wanted, so {@link #join} them. */
    List<Bar> read(PriceHistory history, String symbol, LocalDate today) throws Exception {
        return this == DAY ? history.days(symbol) : history.minutes(symbol, Math.min(minutes, 30), Instant.ofEpochSecond(first(today)));
    }

    /** The next candles before this moment, or none at the beginning. Join them too. */
    List<Bar> readOlder(PriceHistory history, String symbol, long before) throws Exception {
        // All days come at once.
        return this == DAY ? List.of() : history.older().older(symbol, minutes, Instant.ofEpochSecond(before));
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
