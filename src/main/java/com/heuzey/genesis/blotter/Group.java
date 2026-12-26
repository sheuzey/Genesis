package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Status;

/** How the blotter sorts the orders. */
public enum Group {
    ACTIVE("Active orders"),
    /** Also those that filled in part and then ended. */
    FILLED("Filled orders (trades)"),
    UNFILLED("Cancelled and rejected");

    private final String title;

    Group(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }

    public static Group of(Entry e) {
        return e.status() == Status.WORKING || e.status() == Status.UNKNOWN ? ACTIVE : e.filled().signum() > 0 ? FILLED : UNFILLED;
    }
}
