package com.heuzey.genesis.chart;

import java.util.List;

/**
 * What the user picked for one chart.
 *
 * @param macd the MACD's part of the height, from 0 to 1. It counts whenever the chart shows one.
 */
public record ChartSetup(Timeframe timeframe, List<Study> studies, double macd) implements PaneSetup {

    public static final double MACD = 0.25;
    public static final ChartSetup DEFAULT = new ChartSetup(Timeframe.M1, Study.DEFAULT);

    public ChartSetup(Timeframe timeframe, List<Study> studies) {
        this(timeframe, studies, MACD);
    }
}
