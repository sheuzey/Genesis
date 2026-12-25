package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.PriceHistory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** How much time one candle covers. */
public enum Timeframe {

    M1("1m", 1, 5), M5("5m", 5, 20), M15("15m", 15, 60), M30("30m", 30, 90), H1("1h", 60, 180), DAY("1D", 0, 0);

    private final String label;
    private final int minutes;
    /** How many calendar days back the chart begins. */
    private final int lookBack;

    Timeframe(String label, int minutes, int lookBack) {
        this.label = label;
        this.minutes = minutes;
        this.lookBack = lookBack;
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

    /** When the candle that holds this moment began. Both are in seconds since 1970. */
    long start(long time) {
        return this == DAY ? midnight(date(time)) : Math.floorDiv(time, minutes * 60L) * minutes * 60;
    }

    /** Candles from well before this day up to now. They can be smaller than wanted, so {@link #join} them. */
    List<Bar> read(PriceHistory history, String symbol, LocalDate today) throws Exception {
        return this == DAY ? history.days(symbol)
                : history.minutes(symbol, Math.min(minutes, 30), Instant.ofEpochSecond(midnight(today.minusDays(lookBack))));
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
