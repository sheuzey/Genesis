package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Works out the studies candle by candle, oldest first. They are only drawn, never used for an order, so fractions
 * of a price step are fine here.
 */
public final class Indicators {

    interface Calculator {
        /** Puts this candle's numbers into the list, from this place on. It leaves out what there is not. */
        void add(Bar bar, double[] values, int at);

        Calculator copy();
    }

    /** An exponential average. It starts at the first value, and counts once it has seen as many as its length. */
    private static final class Ema implements Calculator {
        private final int length;
        private int seen;
        private double value;

        Ema(int length) {
            this.length = length;
        }

        double next(double next) {
            value = seen++ == 0 ? next : value + (next - value) * 2 / (length + 1);
            return seen < length ? Double.NaN : value;
        }

        @Override
        public void add(Bar bar, double[] values, int at) {
            values[at] = next(bar.close());
        }

        @Override
        public Ema copy() {
            Ema e = new Ema(length);
            e.seen = seen;
            e.value = value;
            return e;
        }
    }

    /** The 12-candle average minus the 26-candle one, and the 9-candle average of that, called the signal. */
    private record Macd(Ema fast, Ema slow, Ema signal) implements Calculator {

        @Override
        public void add(Bar bar, double[] values, int at) {
            fast.next(bar.close());
            boolean early = Double.isNaN(slow.next(bar.close()));
            double macd = fast.value - slow.value;
            values[at] = early ? Double.NaN : macd;
            values[at + 1] = early ? Double.NaN : signal.next(macd);
        }

        @Override
        public Macd copy() {
            return new Macd(fast.copy(), slow.copy(), signal.copy());
        }
    }

    /** The average price of all shares since the first trade of the day, pre-market included. */
    private static final class Vwap implements Calculator {
        private long nextDay;
        private long volume;
        private long traded;

        @Override
        public void add(Bar bar, double[] values, int at) {
            if (bar.time() >= nextDay) {
                nextDay = Timeframe.midnight(Timeframe.date(bar.time()).plusDays(1));
                volume = 0;
                traded = 0;
            }
            volume += bar.volume();
            traded += bar.traded();
            values[at] = volume > 0 ? (double) traded / volume : Double.NaN;
        }

        @Override
        public Vwap copy() {
            Vwap v = new Vwap();
            v.nextDay = nextDay;
            v.volume = volume;
            v.traded = traded;
            return v;
        }
    }

    /** For a study that has no numbers here. */
    private static final Calculator NOTHING = new Calculator() {
        @Override
        public void add(Bar bar, double[] values, int at) {
        }

        @Override
        public Calculator copy() {
            return this;
        }
    };

    private final List<Study> studies;
    private final List<Calculator> calculators;

    public Indicators(ChartSetup setup) {
        this(setup, true);
    }

    /** @param wholeDay whether the candles begin with the first trades of a day. If not, there is no VWAP, because it would be wrong */
    public Indicators(ChartSetup setup, boolean wholeDay) {
        studies = setup.studies();
        calculators = studies.stream().map(s -> switch (s.kind()) {
            case VOLUME, PIVOTS -> NOTHING;
            case EMA -> new Ema(s.length());
            case MACD -> new Macd(new Ema(12), new Ema(26), new Ema(9));
            // An average that starts over each day means nothing for candles of a day or more.
            case VWAP -> setup.timeframe().isIntraday() && wholeDay ? new Vwap() : NOTHING;
            // They change every few minutes.
            case HALT_BANDS -> setup.timeframe().seconds() <= Timeframe.H1.seconds() ? new HaltBands(setup.timeframe()) : NOTHING;
        }).toList();
    }

    private Indicators(Indicators from) {
        studies = from.studies;
        calculators = from.calculators.stream().map(Calculator::copy).toList();
    }

    /** A second one that goes on from here, while this one stays as it is. */
    public Indicators copy() {
        return new Indicators(this);
    }

    /** For candles that begin today: the closing price of the day before, which the halt bands need, or 0. */
    public void closeBefore(long price) {
        calculators.forEach(c -> {
            if (c instanceof HaltBands bands) {
                bands.closeBefore(price);
            }
        });
    }

    public List<ChartRow> add(List<Bar> bars) {
        return add(bars, List.of());
    }

    /** @param limits the price limits that the exchanges sent for these candles, oldest first */
    public List<ChartRow> add(List<Bar> bars, List<Limits> limits) {
        calculators.forEach(c -> {
            if (c instanceof HaltBands bands) {
                bands.sent(limits);
            }
        });
        int size = studies.stream().mapToInt(Study::values).sum();
        List<ChartRow> rows = new ArrayList<>(bars.size());
        for (Bar b : bars) {
            double[] values = new double[size];
            Arrays.fill(values, Double.NaN);
            int at = 0;
            for (int i = 0; i < calculators.size(); i++) {
                calculators.get(i).add(b, values, at);
                at += studies.get(i).values();
            }
            rows.add(new ChartRow(b, values));
        }
        return rows;
    }
}
