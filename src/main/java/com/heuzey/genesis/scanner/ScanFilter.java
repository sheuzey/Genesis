package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Px;

/**
 * Which stocks the user wants to see. 0 means that it does not matter.
 *
 * @param lowest   the price, in {@link Px} units
 * @param highest  the same
 * @param change   since the closing price of the day before, in percent
 * @param relative today's volume, compared with the whole volume of a usual day
 * @param shares   the largest float. Stocks whose float is not known stay in the list
 * @param withNews only those with news since the last close
 * @param rise     how much a stock has to rise to count as running, in percent. That has nothing to do with the other numbers
 *                 but the price and the float. With 0 nobody looks for runs
 * @param minutes  within this time
 */
public record ScanFilter(long lowest, long highest, double change, double relative, long shares, boolean withNews, double rise, int minutes) {

    public static final int MOST_MINUTES = 10;

    /** What many who trade small companies begin with. Nobody has shown that it works better than other numbers. */
    public static final ScanFilter USUAL = new ScanFilter(Px.DOLLAR, 20 * Px.DOLLAR, 10, 5, 20_000_000, false, 5, 2);

    /** Null if the user does not look for runs. */
    Runs.Rule rule() {
        return rise <= 0 ? null : new Runs.Rule(rise, Math.clamp(minutes, 1, MOST_MINUTES), lowest, highest);
    }

    boolean takesPrice(long price) {
        return price >= lowest && (highest == 0 || price <= highest);
    }

    /** @param now NaN if it is not known, and then it only passes if it does not matter */
    boolean takesVolume(double now) {
        return relative <= 0 || now >= relative;
    }

    /** @param free null if it is not known */
    boolean takesFloat(Long free) {
        return shares <= 0 || free == null || free <= shares;
    }
}
