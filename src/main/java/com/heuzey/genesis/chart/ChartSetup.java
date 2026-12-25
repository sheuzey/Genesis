package com.heuzey.genesis.chart;

import java.util.List;

/** What the user picked for one chart. */
public record ChartSetup(Timeframe timeframe, List<Study> studies) {

    public static final ChartSetup DEFAULT = new ChartSetup(Timeframe.M1, Study.DEFAULT);
}
