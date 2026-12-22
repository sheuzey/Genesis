package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed.Side;

import java.math.BigDecimal;

/** Schwab's four words for a stock order. The position decides which one is right. */
public enum Instruction {
    BUY(Side.BUY, "BUY"), SELL(Side.SELL, "SELL"), SELL_SHORT(Side.SELL, "SHORT"), BUY_TO_COVER(Side.BUY, "COVER");

    private final Side side;
    private final String label;

    Instruction(Side side, String label) {
        this.side = side;
        this.label = label;
    }

    public static Instruction of(Side side, BigDecimal position) {
        if (side == Side.BUY) {
            return position.signum() < 0 ? BUY_TO_COVER : BUY;
        }
        return position.signum() > 0 ? SELL : SELL_SHORT;
    }

    public Side side() {
        return side;
    }

    public String label() {
        return label;
    }

    /** True if it starts or adds to a position, rather than reducing one. */
    public boolean opens() {
        return this == BUY || this == SELL_SHORT;
    }
}
