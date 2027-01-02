package com.heuzey.genesis.chart;

import java.util.List;

/**
 * Something that a chart shows besides its candles.
 *
 * @param length how many candles an {@link Kind#EMA} looks back, and 0 for the others
 */
public record Study(Kind kind, int length) {

    public enum Kind {
        VOLUME("Volume", 0), VWAP("VWAP", 1), MACD("MACD", 2), EMA("EMA", 1), HALT_BANDS("Halt bands", HaltBands.VALUES),
        /** {@link Pivots}. They belong to the whole chart and not to a candle. */
        PIVOTS("Pivot levels", 0);

        private final String label;
        private final int values;

        Kind(String label, int values) {
            this.label = label;
            this.values = values;
        }
    }

    public static final int MOST = 500;
    public static final Study VOLUME = new Study(Kind.VOLUME, 0);
    public static final Study VWAP = new Study(Kind.VWAP, 0);
    public static final Study MACD = new Study(Kind.MACD, 0);
    public static final Study HALT_BANDS = new Study(Kind.HALT_BANDS, 0);
    public static final Study PIVOTS = new Study(Kind.PIVOTS, 0);
    /** All that have no length to choose. */
    public static final List<Study> SINGLE = List.of(VOLUME, VWAP, MACD, HALT_BANDS, PIVOTS);
    public static final List<Study> DEFAULT = List.of(VOLUME, VWAP, MACD, ema(9), ema(20), PIVOTS);

    public static Study ema(int length) {
        return new Study(Kind.EMA, length);
    }

    /** Reads a {@link #label}. Null if there is no such study. */
    public static Study of(String label) {
        for (Study s : SINGLE) {
            if (s.label().equals(label)) {
                return s;
            }
        }
        if (label.matches("EMA \\d{1,3}")) {
            int length = Integer.parseInt(label.substring(4));
            return length >= 2 && length <= MOST ? ema(length) : null;
        }
        return null;
    }

    /** How many numbers it has for each candle. The volume has none, because it is in the candle itself, and neither have the pivots. */
    public int values() {
        return kind.values;
    }

    public String label() {
        return kind == Kind.EMA ? kind.label + " " + length : kind.label;
    }
}
