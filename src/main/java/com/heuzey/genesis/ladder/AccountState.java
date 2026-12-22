package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.AccountFeed;

/** The newest position and orders for one symbol. A feed thread writes and the UI thread reads. */
public final class AccountState implements AccountFeed.Listener {

    private volatile AccountFeed.Snapshot snapshot;
    private volatile String unknown = "Loading";
    private long latest;

    @Override
    public synchronized void onSnapshot(AccountFeed.Snapshot newSnapshot) {
        // Two readers can finish out of order. The older answer loses.
        if (newSnapshot.asOf() - latest < 0 && latest != 0) {
            return;
        }
        latest = newSnapshot.asOf();
        snapshot = newSnapshot;
        unknown = null;
    }

    @Override
    public synchronized void onUnknown(String reason) {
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
