package com.heuzey.genesis.ui;

import java.util.Arrays;

/** The most recent timings, for the debug overlay. */
final class LatencyWindow {

    private final long[] nanos;
    private long count;

    LatencyWindow(int size) {
        nanos = new long[size];
    }

    void add(long value) {
        nanos[(int) (count++ % nanos.length)] = value;
    }

    /** In milliseconds, or 0 before the first sample. */
    double percentile(double p) {
        int size = (int) Math.min(count, nanos.length);
        if (size == 0) {
            return 0;
        }
        long[] sorted = Arrays.copyOf(nanos, size);
        Arrays.sort(sorted);
        return sorted[Math.clamp((int) Math.ceil(p / 100 * size) - 1, 0, size - 1)] / 1e6;
    }
}
