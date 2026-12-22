package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.AccountFeed;

/** The newest position and orders for one symbol. A feed thread writes and the UI thread reads. */
public final class AccountState implements AccountFeed.Listener {

    private volatile AccountFeed.Snapshot snapshot;
    private volatile String unknown = "Loading";

    @Override
    public void onSnapshot(AccountFeed.Snapshot newSnapshot) {
        snapshot = newSnapshot;
        unknown = null;
    }

    @Override
    public void onUnknown(String reason) {
        unknown = reason;
        snapshot = null;
    }

    /** Null while the position is unknown. */
    public AccountFeed.Snapshot snapshot() {
        return snapshot;
    }

    /** Why the position is unknown, or null if it is known. */
    public String unknown() {
        return unknown;
    }
}
