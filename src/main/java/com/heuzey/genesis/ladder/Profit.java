package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.Px;

import java.math.BigDecimal;

/** Profit and loss on the open position. */
public final class Profit {

    private Profit() {
    }

    /**
     * The total at a price if one more order filled first. Right for orders that add to a position and
     * for ones that reduce it, where part of the total no longer depends on the price.
     *
     * @param shares negative for a sell
     */
    public static BigDecimal ifFilled(Position p, long shares, long fill, long at) {
        return open(p, at).add(Px.toDecimal(at - fill).multiply(BigDecimal.valueOf(shares)));
    }

    /** Works for shorts too, because their share count is negative. */
    public static BigDecimal open(Position p, long last) {
        return Px.toDecimal(last).subtract(p.averagePrice()).multiply(p.shares());
    }
}
