package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.Px;

import java.util.Arrays;

/**
 * Which price each ladder row shows. A row number is its price divided by the increment, so the same
 * price always has the same number. Row 0 on screen is the highest price.
 */
public final class LadderGrid {

    /** In ticks. With one-cent ticks this runs from $0.01 to $100. */
    private static final int[] ZOOMS = {1, 2, 5, 10, 25, 50, 100, 150, 200, 250, 500, 1_000, 2_000, 2_500, 5_000, 10_000};
    /** The market price may wander this far from the top or bottom edge before the view recenters. */
    private static final double EDGE = 0.2;
    private static final long CENTER_EVERY = 4_000_000_000L;

    private long tick = 100;
    private int zoom;
    private int rows = 1;
    private long topRow;
    private boolean placed;
    private boolean following = true;
    private long nextCenter;

    public long increment() {
        return tick * ZOOMS[zoom];
    }

    /** The row nearest to a price. */
    public long rowOf(long price) {
        return Math.floorDiv(price + increment() / 2, increment());
    }

    /** Bids round down, so a bucket never shows a better price than exists. */
    public long bidRow(long price) {
        return Math.floorDiv(price, increment());
    }

    /** Asks round up, for the same reason. */
    public long askRow(long price) {
        return Math.ceilDiv(price, increment());
    }

    /** Screen position of a row. It can be off screen: negative above, {@link #rows()} or more below. */
    public long indexOf(long row) {
        return topRow - row;
    }

    public long priceAt(int index) {
        return (topRow - index) * increment();
    }

    public int rows() {
        return rows;
    }

    public boolean placed() {
        return placed;
    }

    /** True while the view keeps the market price in sight by itself. */
    public boolean following() {
        return following;
    }

    /** Puts a price in the middle, and follows it from here on. */
    public void center(long price) {
        tick = Px.tick(price);
        topRow = rowOf(price) + rows / 2;
        placed = true;
        following = true;
    }

    /** How many ticks one row covers. */
    public int step() {
        return ZOOMS[zoom];
    }

    /** Takes {@link #step} back, before there is a price. Any other number is ignored. */
    public void step(int ticks) {
        zoom = Math.max(0, Arrays.binarySearch(ZOOMS, ticks));
    }

    /** Back to one tick per row, which is a cent for stocks at a dollar or more. */
    public void resetZoom() {
        zoom = 0;
    }

    /**
     * Recenters every four seconds, and sooner if the market nears an edge. It keeps the zoom.
     * Never while the mouse is over the ladder: the four seconds start when it leaves.
     *
     * @param now in nanoseconds
     */
    public boolean follow(long price, boolean mouseOver, long now) {
        if (!placed) {
            nextCenter = now + CENTER_EVERY;
            center(price);
            return true;
        }
        if (mouseOver) {
            nextCenter = now + CENTER_EVERY;
            return false;
        }
        long index = indexOf(rowOf(price));
        boolean nearEdge = following && (index < rows * EDGE || index >= rows * (1 - EDGE));
        if (!nearEdge && now - nextCenter < 0) {
            return false;
        }
        nextCenter = now + CENTER_EVERY;
        center(price);
        return true;
    }

    /** Moves the view, positive toward lower prices. The market nearing an edge no longer recenters it, but the timer still does. */
    public void scroll(int by) {
        topRow -= by;
        following = false;
    }

    public boolean canZoom(int by) {
        return zoom + by >= 0 && zoom + by < ZOOMS.length;
    }

    /** Positive zooms out, to a larger increment. The middle price stays in the middle. */
    public void zoom(int by) {
        if (canZoom(by)) {
            long middle = priceAt(rows / 2);
            zoom += by;
            topRow = rowOf(middle) + rows / 2;
        }
    }

    public void resize(int newRows) {
        topRow += newRows / 2 - rows / 2;
        rows = newRows;
    }

    /** Rows come or go at the top, and all others keep their price. */
    public void resizeTop(int newRows) {
        topRow += newRows - rows;
        rows = newRows;
    }

    /** Forgets the price, for a new symbol. Keeps the zoom. */
    public void reset() {
        placed = false;
        following = true;
    }
}
