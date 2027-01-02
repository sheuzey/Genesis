package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent.Limits;

/** Notices when a stock gets close to a price at which it halts. One for each ladder. */
public final class HaltWatch {

    /** A stock is close within this part of its price, and no longer close beyond twice that. */
    private static final int PART = 100;

    private boolean near;
    /** Whether the prices were there before. */
    private boolean known;

    /** For another stock. */
    public void reset() {
        near = false;
        known = false;
    }

    public boolean isNear() {
        return near;
    }

    /**
     * @param top    the newest quote, or null
     * @param limits at which prices it halts, or null if that is not known, it is halted or there are none at this hour
     * @return true at the moment when it gets close. A stock that already was when it was loaded does not count
     */
    public boolean look(Top top, Limits limits) {
        if (top == null || top.last() <= 0 || limits == null) {
            near = false;
            return false;
        }
        // Before a halt the best bid sits at the upper limit, or the best ask at the lower one, even if nothing trades there.
        long up = limits.up() - Math.max(top.last(), top.bid());
        long down = (top.ask() > 0 ? Math.min(top.last(), top.ask()) : top.last()) - limits.down();
        long close = top.last() / PART;
        boolean before = near;
        near = Math.min(up, down) <= (near ? 2 * close : close);
        boolean isNew = near && !before && known;
        known = true;
        return isNew;
    }
}
