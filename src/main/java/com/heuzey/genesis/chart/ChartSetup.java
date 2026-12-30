package com.heuzey.genesis.chart;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What the user picked for one chart.
 *
 * @param spans     how far back it goes, for each timeframe where that is not the usual one
 * @param vwapWidth how thick the line of the VWAP is, in pixels. It counts whenever the chart shows it
 * @param volume    the volume's part of the height, from 0 to 1. It counts in the same way
 * @param macd      the same for the MACD
 */
public record ChartSetup(Timeframe timeframe, Map<Timeframe, Span> spans, List<Study> studies, int vwapWidth, double volume, double macd) implements PaneSetup {

    /** One more than the other lines have. */
    public static final int VWAP_WIDTH = 3;
    /** As much as a box with one digit has room for. */
    public static final int MOST_WIDTH = 9;
    public static final double VOLUME = 0.18;
    public static final double MACD = 0.25;
    public static final ChartSetup DEFAULT = new ChartSetup(Timeframe.M1, Study.DEFAULT);

    public ChartSetup(Timeframe timeframe, List<Study> studies) {
        this(timeframe, Map.of(), studies, VWAP_WIDTH, VOLUME, MACD);
    }

    /** How far back it goes now. */
    public Span span() {
        return spans.getOrDefault(timeframe, Span.usual(timeframe));
    }

    /** Each timeframe keeps its own. */
    public ChartSetup with(Span span) {
        Map<Timeframe, Span> all = new EnumMap<>(Timeframe.class);
        all.putAll(spans);
        all.put(timeframe, span);
        if (span == Span.usual(timeframe)) {
            all.remove(timeframe);
        }
        return new ChartSetup(timeframe, Map.copyOf(all), studies, vwapWidth, volume, macd);
    }

    public ChartSetup with(Timeframe other) {
        return new ChartSetup(other, spans, studies, vwapWidth, volume, macd);
    }

    public ChartSetup with(List<Study> others) {
        return new ChartSetup(timeframe, spans, others, vwapWidth, volume, macd);
    }

    public ChartSetup withVwapWidth(int pixels) {
        return new ChartSetup(timeframe, spans, studies, pixels, volume, macd);
    }
}
