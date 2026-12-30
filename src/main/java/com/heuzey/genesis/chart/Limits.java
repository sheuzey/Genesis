package com.heuzey.genesis.chart;

/**
 * The prices between which a stock could trade for a while, as the exchanges sent them, in {@link com.heuzey.genesis.feed.Px} units.
 *
 * @param from  in seconds since 1970
 * @param until {@link Long#MAX_VALUE} as long as they apply
 */
public record Limits(long from, long until, long up, long down) {

    Limits until(long time) {
        return new Limits(from, time, up, down);
    }

    boolean isOn() {
        return until == Long.MAX_VALUE;
    }
}
