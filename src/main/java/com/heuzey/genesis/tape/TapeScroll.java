package com.heuzey.genesis.tape;

/** Which rows are in view. Live means following the newest row, at the bottom. */
public final class TapeScroll {

    private int top;
    private boolean live = true;

    /** Rows to move, negative for up. Reaching the bottom goes live again. */
    public void scrollBy(int rows, int count, int visible) {
        int last = Math.max(0, count - visible);
        top = Math.clamp((long) top(count, visible) + rows, 0, last);
        live = top == last;
    }

    /** First visible row. While paused it stays put, however many trades arrive. */
    public int top(int count, int visible) {
        int last = Math.max(0, count - visible);
        return live ? last : Math.min(top, last);
    }

    public boolean live() {
        return live;
    }

    public void jumpToLive() {
        live = true;
    }
}
