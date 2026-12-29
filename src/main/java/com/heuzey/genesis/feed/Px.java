package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Whole-number prices: one unit is $0.0001, the smallest step a US stock can be quoted in. */
public final class Px {

    public static final long DOLLAR = 10_000;
    public static final long CENT = 100;

    private Px() {
    }

    /** Trades can print between quoted prices, so anything finer is rounded to the nearest unit. */
    public static long of(BigDecimal price) {
        return price.movePointRight(4).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public static BigDecimal toDecimal(long units) {
        return BigDecimal.valueOf(units, 4);
    }

    /** The quoting step at this price: a cent, or $0.0001 below one dollar. */
    public static long tick(long price) {
        return price < DOLLAR ? 1 : CENT;
    }

    public static String format(long units) {
        return format(toDecimal(units));
    }

    /** At least two decimals, and more only when needed. */
    public static String format(BigDecimal price) {
        BigDecimal d = price.stripTrailingZeros();
        return d.setScale(Math.max(2, d.scale())).toPlainString();
    }
}
