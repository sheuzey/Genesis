package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed.Side;

import java.math.BigDecimal;

/** Schwab's four words for a stock order. The position decides which one is right. */
public enum Instruction {
    BUY(Side.BUY, "BUY", "Bought"), SELL(Side.SELL, "SELL", "Sold"), SELL_SHORT(Side.SELL, "SHORT", "Shorted"),
    BUY_TO_COVER(Side.BUY, "COVER", "Covered");

    private final Side side;
    private final String label;
    private final String done;

    Instruction(Side side, String label, String done) {
        this.side = side;
        this.label = label;
        this.done = done;
    }

    /** Null for a word that is not one of the four, such as those for options. */
    public static Instruction parse(String word) {
        try {
            return valueOf(word);
        } catch (IllegalArgumentException e) {
            return null;
        }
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

    /** For an order that filled, such as "Bought". */
    public String done() {
        return done;
    }

    /** True if it starts or adds to a position, rather than reducing one. */
    public boolean opens() {
        return this == BUY || this == SELL_SHORT;
    }
}
