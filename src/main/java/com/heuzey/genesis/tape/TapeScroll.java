package com.heuzey.genesis.tape;

/** Which rows are in view. The newest row is at the top, and live means following it. */
public final class TapeScroll {

    private int first;
    private boolean live = true;

    /** Rows to move, positive for down, toward older trades. Reaching the top goes live again. */
    public void scrollBy(int rows, int count, int visible) {
        int newest = count - 1;
        first = Math.clamp((long) first(count, visible) - rows, Math.min(newest, visible - 1), newest);
        live = first == newest;
    }

    /**
     * Index of the row at the top of the view, or -1 if there are none. Older rows follow below it.
     * While paused it stays put, however many trades arrive.
     */
    public int first(int count, int visible) {
        int newest = count - 1;
        return live ? newest : Math.clamp(first, Math.min(newest, visible - 1), newest);
    }

    /** Tells a paused view that the oldest rows are gone, so it stays on the trades it was showing. */
    public void oldestRemoved(int rows) {
        first -= rows;
    }

    public boolean live() {
        return live;
    }

    public void jumpToLive() {
        live = true;
    }
}
