package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Headline;

import java.time.Instant;

/**
 * One stock in the scanner's list.
 *
 * @param change   since the closing price of the day before, in percent
 * @param relative today's volume, compared with the whole volume of a usual day, or NaN if that is not known
 * @param free     its float, or null if that is not known
 * @param news     the newest article since the last close, or null
 * @param since    when it came into the list, or {@link Instant#MIN} if it was there from the start
 */
public record Mover(Listing listing, Traded traded, double change, double relative, Long free, Headline news, Instant since) {

    public String symbol() {
        return listing.symbol();
    }
}
