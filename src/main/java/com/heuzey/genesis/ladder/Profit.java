package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.Px;

import java.math.BigDecimal;

/** Profit and loss on the open position. */
public final class Profit {

    private Profit() {
    }

    /** Works for shorts too, because their share count is negative. */
    public static BigDecimal open(Position p, long last) {
        return Px.toDecimal(last).subtract(p.averagePrice()).multiply(p.shares());
    }
}
