package com.heuzey.genesis.scanner;

import java.time.Instant;

/**
 * What a stock did today.
 *
 * @param price  the last one, in {@link com.heuzey.genesis.feed.Px} units
 * @param volume with the shares from before the opening and after the close, or {@link #UNKNOWN}
 * @param at     when it last traded, or null if that trade was reported late. So it says nothing about whether the stock trades now
 */
public record Traded(long price, long volume, Instant at) {

    public static final long UNKNOWN = -1;
}
