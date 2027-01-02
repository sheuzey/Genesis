package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Headline;

/**
 * A stock that runs, or did so lately, with what is known about it.
 *
 * @param change since the closing price of the day before, in percent, or NaN if that is not known
 * @param free   its float, or null if that is not known
 * @param news   the newest article since the last close, or null
 */
public record Runner(Listing listing, Runs.Run run, double change, Long free, Headline news) {

    public String symbol() {
        return listing.symbol();
    }
}
