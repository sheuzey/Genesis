package com.heuzey.genesis.measure;

import java.util.Arrays;

/** Collects numbers and answers percentiles. Keeps every sample, so results are exact. */
final class Distribution {

    private long[] values = new long[1024];
    private int size;
    private boolean sorted = true;

    void add(long value) {
        if (size == values.length) {
            values = Arrays.copyOf(values, size * 2);
        }
        values[size++] = value;
        sorted = false;
    }

    int size() {
        return size;
    }

    /** Nearest-rank percentile, 0 to 100. */
    long percentile(double p) {
        if (size == 0) {
            throw new IllegalStateException("no samples");
        }
        if (!sorted) {
            Arrays.sort(values, 0, size);
            sorted = true;
        }
        return values[Math.clamp((int) Math.ceil(p / 100 * size) - 1, 0, size - 1)];
    }
}
