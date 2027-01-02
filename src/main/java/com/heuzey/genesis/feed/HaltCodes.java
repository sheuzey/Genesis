package com.heuzey.genesis.feed;

import java.util.Set;

/** What the exchanges' codes for the reasons of a halt mean. */
public final class HaltCodes {

    /** The reasons that mean a volatility pause, on both tapes. */
    private static final Set<String> VOLATILITY = Set.of("M", "LUDP", "LUDS", "T5", "T7");

    private HaltCodes() {
    }

    public static boolean isVolatility(String code) {
        return VOLATILITY.contains(code);
    }

    /** @param other for a code that is not known here */
    public static String reason(String code, String other) {
        return isVolatility(code) ? "Volatility pause" : switch (code) {
            case "T1", "P" -> "News pending";
            case "T2", "D" -> "News released";
            case "T3" -> "News released, reopening is set";
            case "T6" -> "Unusual market activity";
            case "T12", "A" -> "The exchange asked the company for information";
            case "H10" -> "Suspended by the SEC";
            case "I" -> "Order imbalance";
            case "IPO1", "IPOQ", "IPOE" -> "New listing, not trading yet";
            case "M1" -> "Change of the shares, such as a split";
            case "MWC1", "1" -> "Market-wide halt, level 1";
            case "MWC2", "2" -> "Market-wide halt, level 2";
            case "MWC3", "3" -> "Market-wide halt, level 3";
            default -> other;
        };
    }
}
