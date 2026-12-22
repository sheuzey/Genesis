package com.heuzey.genesis.orders;

/** Which part of the trading day it is. */
public enum Session {
    PRE("PRE-MARKET"), GAP("SESSION GAP"), REGULAR("REGULAR"), AFTER("AFTER-HOURS"), CLOSED("CLOSED"),
    UNKNOWN("HOURS UNKNOWN");

    private final String label;

    Session(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Whether an order for these hours can fill now. */
    public boolean fills(Hours hours) {
        return this == REGULAR || hours == Hours.EXT && (this == PRE || this == AFTER);
    }
}
