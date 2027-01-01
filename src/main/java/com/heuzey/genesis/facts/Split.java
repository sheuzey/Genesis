package com.heuzey.genesis.facts;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Some old shares become some new ones.
 *
 * @param date the first day on which the stock trades with the new number of shares
 */
public record Split(LocalDate date, BigDecimal newShares, BigDecimal oldShares) {

    /** Whether there are fewer shares after it. Companies do that to get a low price up. */
    public boolean isReverse() {
        return newShares.compareTo(oldShares) < 0;
    }

    /** Such as 1:20, for one new share in place of 20. */
    public String label() {
        return newShares.stripTrailingZeros().toPlainString() + ":" + oldShares.stripTrailingZeros().toPlainString();
    }
}
