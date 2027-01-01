package com.heuzey.genesis.scanner;

import com.heuzey.genesis.facts.Split;

/**
 * A stock, and what is known about it from the days before.
 *
 * @param name        the company
 * @param closeBefore the closing price of the last day, in {@link com.heuzey.genesis.feed.Px} units, or 0 if it is new. After a split it is in new shares
 * @param usualVolume the average of the last {@link #DAYS} days, or 0
 * @param split       one that takes effect on this day, or null
 */
public record Listing(String symbol, String name, long closeBefore, long usualVolume, Split split) {

    public static final int DAYS = 20;
}
