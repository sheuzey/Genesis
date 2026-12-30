package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * What the broker has booked for an account: every fill with the fees it charged, wherever the order was placed.
 *
 * @param trades  oldest first, and those of the same second in the order they happened
 * @param leftOut how many more there were that are no stocks, or that the broker does not count
 */
public record BookedTrades(List<Trade> trades, int leftOut) {

    /**
     * Some shares that filled together.
     *
     * @param fund       whether it is a fund that trades like a stock, such as an ETF, as far as the broker says
     * @param shares     negative when sold
     * @param opens      true if it opened a position or added to one, false if it closed one, null if the broker did not say
     * @param commission negative when it was charged
     * @param fees       all others, also negative when charged
     */
    public record Trade(Instant at, String symbol, boolean fund, BigDecimal shares, BigDecimal price, Boolean opens,
                        BigDecimal commission, BigDecimal fees) {
    }
}
