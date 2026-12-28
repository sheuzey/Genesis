package com.heuzey.genesis.chart;

import java.util.function.Function;

/**
 * Which candles a chart shows. Those that the user picked, as long as they fit. With more of them than the chart has
 * pixels it shows larger ones instead, so that the user can zoom out until all of the history is in view. That also takes
 * far fewer to read and to draw: ten years have two million candles of one minute.
 */
public final class Zoom {

    /** With fewer pixels than this for each candle, larger ones take over. */
    private static final double LEAST = 1;
    /** The smaller ones only come back with more room, or a chart at the limit would go back and forth. */
    private static final double LEAST_BACK = 1.5;
    /** How many older candles are worth reading only to show smaller ones. */
    private static final int MOST_TO_READ = 50_000;
    /** The part of the view that can stay empty before larger candles, which go back further, fill it. */
    private static final double EMPTY = 0.2;
    /** Two sources do not begin on exactly the same day. */
    private static final long ABOUT = 7 * 86_400;

    /**
     * What the user looks at, in seconds since 1970.
     *
     * @param to    {@link #NEWEST} if the newest candle is in view
     * @param width in pixels
     */
    public record View(long from, long to, int width) {

        public static final long NEWEST = Long.MAX_VALUE;
    }

    /**
     * What is known of the candles of one size.
     *
     * @param first    when the first one began, or will begin once they are read
     * @param complete whether there are no older ones to read
     * @param count    how many the view has room for, or {@link Double#NaN} before they are read
     * @param empty    the part of the view before the first one, from 0 to 1
     */
    public record Known(long first, boolean complete, double count, double empty) {

        public static Known unread(long first) {
            return new Known(first, false, Double.NaN, 0);
        }

        public static Known of(Timeline candles, boolean complete, View view) {
            double from = candles.place(view.from);
            double count = Math.max(1, (view.to == View.NEWEST ? candles.count() : candles.place(view.to)) - from);
            return new Known(candles.time(0), complete, count, Math.max(0, -from) / count);
        }
    }

    private Zoom() {
    }

    /**
     * The candles that fit the view best.
     *
     * @param chosen what the user picked
     * @param now    what the chart shows now. Without any of those there is nothing to go by
     * @param ready  true for the best of those that are read as far as the user looks, and otherwise the best of all
     */
    public static Timeframe pick(Timeframe chosen, Timeframe now, View view, boolean ready, Function<Timeframe, Known> known) {
        Known shown = known.apply(now);
        if (Double.isNaN(shown.count)) {
            return now;
        }
        for (Timeframe t : Timeframe.values()) {
            // Half an hour is only there for who picks it. The steps are small enough without it.
            if (t.compareTo(chosen) < 0 || t == Timeframe.M30 && t != chosen) {
                continue;
            }
            Known k = known.apply(t);
            if (ready && t != now && (Double.isNaN(k.count) || !k.complete && k.first > Math.max(view.from, shown.first))) {
                continue;
            }
            double count = Double.isNaN(k.count) ? shown.count * t.perDay() / now.perDay() : k.count;
            boolean back = t.compareTo(now) < 0;
            if (view.width / count >= (back ? LEAST_BACK : LEAST) && reaches(t, back, k, view, known)) {
                return t;
            }
        }
        return ready ? now : Timeframe.MONTH;
    }

    /** Whether these candles go back as far as the user looks, or will soon. */
    private static boolean reaches(Timeframe t, boolean back, Known k, View view, Function<Timeframe, Known> known) {
        if (!t.isIntraday() || k.first <= view.from) {
            return true;
        }
        if (!k.complete) {
            return (k.first - view.from) / 86_400.0 * 5 / 7 * t.perDay() <= MOST_TO_READ;
        }
        return isWhole(t, known) || !back && k.empty < EMPTY;
    }

    /** Whether these go back to the first day of the stock, so that there is no more to see. */
    public static boolean isWhole(Timeframe t, Function<Timeframe, Known> known) {
        Known days = known.apply(Timeframe.DAY);
        Known k = known.apply(t);
        return days.complete && k.complete && days.first >= k.first - ABOUT;
    }
}
