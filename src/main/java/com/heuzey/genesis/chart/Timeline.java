package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;

import java.util.List;

/**
 * Where a moment is among the candles of a chart. A chart has a place for each candle and none for the time between
 * them, such as nights, so this counts candles. Before the first and after the last known one it estimates.
 *
 * @param past  the candles before today
 * @param today the ones after them
 */
public record Timeline(Timeframe timeframe, List<Bar> past, List<Bar> today) {

    /** The place of the first candle from this time on, or the end. */
    public static int find(List<Bar> bars, long time) {
        int from = 0;
        int to = bars.size();
        while (from < to) {
            int i = (from + to) >>> 1;
            if (bars.get(i).time() < time) {
                from = i + 1;
            } else {
                to = i;
            }
        }
        return from;
    }

    /**
     * The place of this time, counted from 0. Part way through a candle it is a fraction, so that a line keeps its slope on
     * a chart with larger candles. If nothing traded then, it is the next candle.
     */
    public double place(long time) {
        if (count() == 0) {
            return 0;
        }
        long start = timeframe.start(time);
        if (start < at(0).time()) {
            return (time - at(0).time()) / before();
        }
        int i = find(past, start);
        i = i < past.size() ? i : i + find(today, start);
        if (i == count()) {
            return i - 1 + (start - at(i - 1).time()) / (double) timeframe.seconds() + timeframe.part(time);
        }
        return i + (at(i).time() == start ? timeframe.part(time) : 0);
    }

    /** The other way around. */
    public long time(double place) {
        if (count() == 0) {
            return 0;
        }
        if (place < 0) {
            return at(0).time() + Math.round(place * before());
        }
        int i = (int) Math.min(place, count() - 1);
        long later = (long) (place - i);
        return timeframe.within(at(i).time() + later * timeframe.seconds(), place - i - later);
    }

    private int count() {
        return past.size() + today.size();
    }

    private Bar at(int place) {
        return place < past.size() ? past.get(place) : today.get(place - past.size());
    }

    /** The usual time from one candle to the next, with nights and weekends, for those that are not known yet. */
    private double before() {
        return count() < 2 ? timeframe.seconds() : (double) (at(count() - 1).time() - at(0).time()) / (count() - 1);
    }
}
