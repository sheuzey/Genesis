package com.heuzey.genesis.chart;

import java.util.List;

/**
 * What the user picked for one chart.
 *
 * @param vwapWidth how thick the line of the VWAP is, in pixels. It counts whenever the chart shows it
 * @param volume    the volume's part of the height, from 0 to 1. It counts in the same way
 * @param macd      the same for the MACD
 */
public record ChartSetup(Timeframe timeframe, List<Study> studies, int vwapWidth, double volume, double macd) implements PaneSetup {

    /** One more than the other lines have. */
    public static final int VWAP_WIDTH = 3;
    /** As much as a box with one digit has room for. */
    public static final int MOST_WIDTH = 9;
    public static final double VOLUME = 0.18;
    public static final double MACD = 0.25;
    public static final ChartSetup DEFAULT = new ChartSetup(Timeframe.M1, Study.DEFAULT);

    public ChartSetup(Timeframe timeframe, List<Study> studies) {
        this(timeframe, studies, VWAP_WIDTH, VOLUME, MACD);
    }

    public ChartSetup with(Timeframe other) {
        return new ChartSetup(other, studies, vwapWidth, volume, macd);
    }

    public ChartSetup with(List<Study> others) {
        return new ChartSetup(timeframe, others, vwapWidth, volume, macd);
    }

    public ChartSetup withVwapWidth(int pixels) {
        return new ChartSetup(timeframe, studies, pixels, volume, macd);
    }
}
