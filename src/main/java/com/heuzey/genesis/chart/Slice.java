package com.heuzey.genesis.chart;

/**
 * The part of all candles that a chart draws from. Drawing takes longer the more candles it has, and the ladder waits
 * for it. So the page gets those in view and enough on both sides to go on from there.
 *
 * @param from the first one
 * @param to   the one after the last
 */
public record Slice(int from, int to) {

    /** The least on each side of the view before the next part is due. */
    private static final int MARGIN = 300;
    /** Older candles take a while to come, so they are due much earlier. */
    private static final int READ_MARGIN = 1_500;

    /**
     * @param middle the candle in the middle of the view
     * @param count  how many fit into the view
     * @param total  how many there are
     */
    public static Slice around(int middle, int count, int total) {
        int room = count / 2 + margin(count) * 3 / 2;
        return new Slice(Math.max(0, middle - room), Math.min(total, middle + room));
    }

    /** Whether the user can go on for a while in both directions. */
    public boolean covers(int middle, int count, int total) {
        int room = count / 2 + margin(count);
        return (from == 0 || middle - room >= from) && (to == total || middle + room <= to);
    }

    /** Whether the view is so close to the first candle that older ones should be read. */
    public static boolean isNearStart(int middle, int count) {
        return middle - count / 2 < Math.max(READ_MARGIN, 2 * count);
    }

    /** One drag with the mouse goes as far as the view is wide. */
    private static int margin(int count) {
        return Math.max(MARGIN, count);
    }
}
