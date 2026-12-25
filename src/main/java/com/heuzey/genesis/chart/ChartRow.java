package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;

import java.util.Arrays;

/**
 * A candle with the numbers of each study, in the same units as the prices.
 *
 * @param values in the order of the studies, and {@link Double#NaN} where there is none yet
 */
public record ChartRow(Bar bar, double[] values) {

    @Override
    public boolean equals(Object o) {
        return o instanceof ChartRow(Bar b, double[] v) && b.equals(bar) && Arrays.equals(v, values);
    }

    @Override
    public int hashCode() {
        return bar.hashCode();
    }
}
