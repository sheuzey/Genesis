package com.heuzey.genesis.feed;

/** How to write the symbol of a share class. Inside Genesis it is always BRK/B, as Schwab writes it, because the orders go there. */
public final class ShareClass {

    private ShareClass() {
    }

    /** BRK.B, as Alpaca and MarketNewsAPI write it. */
    public static String withDot(String symbol) {
        return symbol.replace('/', '.');
    }

    /** BRK/B, as Schwab and Genesis write it. */
    public static String withSlash(String symbol) {
        return symbol.replace('.', '/');
    }
}
