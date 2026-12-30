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

    /**
     * @param middle the candle in the middle of the view
     * @param count  how many fit into the view
     * @param first  where the chart begins. It leaves out the candles before that
     * @param total  how many there are, with those
     */
    public static Slice around(int middle, int count, int first, int total) {
        int room = count / 2 + margin(count) * 3 / 2;
        return new Slice(Math.max(first, middle - room), Math.min(total, middle + room));
    }

    /** Whether the user can go on for a while in both directions, and nothing is there that should not be. */
    public boolean covers(int middle, int count, int first, int total) {
        int room = count / 2 + margin(count);
        return (from == first || from > first && middle - room >= from) && (to == total || middle + room <= to);
    }

    /** One drag with the mouse goes as far as the view is wide. */
    private static int margin(int count) {
        return Math.max(MARGIN, count);
    }
}
