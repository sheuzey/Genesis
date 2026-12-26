package com.heuzey.genesis.chart;

/** Something the user drew on the charts of a stock. Prices are in {@link com.heuzey.genesis.feed.Px} units. */
public sealed interface Drawing {

    /** @param time in seconds since 1970 */
    record Point(long time, long price) {
    }

    /** A price that matters, across the whole chart. */
    record Level(long price) implements Drawing {
    }

    /** A straight line between two points. */
    record Line(Point from, Point to) implements Drawing {
    }
}
