package com.heuzey.genesis.feed;

/**
 * One trade of a stock, in less space than {@link FeedEvent.Trade}, because a day can have a million.
 *
 * @param nanos    when it took place, in nanoseconds since 1970
 * @param price    in {@link Px} units
 * @param setsLast as in {@link FeedEvent.Trade}
 * @param atMarket as in {@link FeedEvent.Trade}
 */
public record Print(long nanos, long price, long shares, boolean setsLast, boolean atMarket) {

    /** In seconds since 1970. */
    public long time() {
        return Math.floorDiv(nanos, 1_000_000_000L);
    }
}
