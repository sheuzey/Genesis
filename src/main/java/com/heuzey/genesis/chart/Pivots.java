package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The high and the low of a chart, and the prices between them where the stock stopped or turned, found in its candles. Each
 * is exactly the high or the low of a candle, never of its body. How large a move makes a turn follows from the candles, so a
 * quiet stock and a wild one, and a chart of a day and one of years, all get about as many.
 *
 * @param levels from the lowest price to the highest
 * @param apart  how close two of them can be, as a part of the price. What is closer is one area, and has one level
 */
public record Pivots(List<Level> levels, double apart) {

    public enum Kind {
        /** The highest price of the chart. */
        HIGH,
        /** The lowest. */
        LOW,
        /** Where the price stopped or turned. */
        TURN
    }

    /** @param price in {@link com.heuzey.genesis.feed.Px} units */
    public record Level(Kind kind, long price) {
    }

    public static final Pivots NONE = new Pivots(List.of(), 0);

    /** At most so many above the last price, and as many below it, with the high and the low. */
    static final int EACH_SIDE = 5;
    /** With fewer candles nothing can be called a turn. */
    private static final int LEAST = 10;
    /** The smallest turn takes a move of so many usual candles. */
    private static final double CANDLES = 2;
    /** The large turns of a chart are about this many. What they take is the measure for all others. */
    private static final int LARGE_TURNS = 40;
    private static final double STEP = 1.15;
    /** Turns that are closer together than this part of a large turn's move are at the same level. */
    private static final double SAME = 0.2;
    /** So are those that are closer than this part of the way from the chart's low to its high: one line for each area, and not several next to each other. */
    private static final double CLOSE = 0.07;
    /** A huge turn counts no more than so many large ones. */
    private static final double MOST_WEIGHT = 3;

    /**
     * @param at   the place of its candle
     * @param size the largest move, as a part of the price, with which it still is a turn
     */
    private record Turn(int at, long price, double size) {
    }

    /** @param bars oldest first, and only those that are over: the newest one still moves */
    public static Pivots of(List<Bar> bars) {
        double usual = bars.size() < LEAST ? 0 : usual(bars);
        if (usual <= 0) {
            return NONE;
        }
        // Only the large turns are left as the move gets larger. Each pass notes the move for those that are still there.
        Map<Long, Turn> turns = new HashMap<>();
        double large = 0;
        for (double move = CANDLES * usual; large == 0 || move <= MOST_WEIGHT * large; move *= STEP) {
            int count = 0;
            for (Turn t : turns(bars, move)) {
                // A candle can have both a high and a low that count.
                turns.put(t.price == bars.get(t.at).high() ? t.at : -1L - t.at, t);
                count++;
            }
            if (large == 0 && count <= LARGE_TURNS) {
                large = move;
            }
        }
        Level high = new Level(Kind.HIGH, 0);
        Level low = new Level(Kind.LOW, Long.MAX_VALUE);
        for (Bar b : bars) {
            high = b.high() > high.price ? new Level(Kind.HIGH, b.high()) : high;
            low = b.low() < low.price ? new Level(Kind.LOW, b.low()) : low;
        }
        // In percent and not in dollars: a stock that fell from $250 to $5 has its levels around $5 closer together.
        double apart = Math.max(SAME * large, CLOSE * Math.log((double) high.price / low.price));
        return new Pivots(strongest(high, low, bars.getLast().close(), join(turns.values(), apart, large, bars.size()), apart), apart);
    }

    /** With the candle that is still going on, which can be higher or lower than all before it. */
    public Pivots with(Bar newest) {
        List<Level> all = new ArrayList<>(levels);
        for (Level l : levels) {
            long price = l.kind == Kind.HIGH ? Math.max(l.price, newest.high()) : l.kind == Kind.LOW ? Math.min(l.price, newest.low()) : l.price;
            if (price != l.price) {
                all.removeIf(other -> other.kind == Kind.TURN && isNear(other.price, price, apart));
                all.remove(l);
                all.add(new Level(l.kind, price));
            }
        }
        all.sort(Comparator.comparingLong(Level::price));
        return new Pivots(List.copyOf(all), apart);
    }

    /** Those without one of these prices right next to them. The high and the low are only left out if it is exactly theirs. */
    public List<Level> without(Collection<Long> prices) {
        return levels.stream().filter(l -> prices.stream().noneMatch(p -> p == l.price || l.kind == Kind.TURN && isNear(p, l.price, beside()))).toList();
    }

    /** Without the high and the low, for where something else marks those. */
    public Pivots turns() {
        return new Pivots(levels.stream().filter(l -> l.kind == Kind.TURN).toList(), apart);
    }

    /**
     * Those of several charts of one stock, each with its name and its timeframe. Where two charts have a level in the same area
     * there is one, at the price of the longer timeframe, because more money changed hands there.
     */
    public static List<KeyLevels.Level> ofCharts(List<Map.Entry<Timeframe, Pivots>> charts) {
        List<KeyLevels.Level> all = new ArrayList<>();
        charts.stream().sorted(Map.Entry.<Timeframe, Pivots>comparingByKey().reversed()).forEach(chart -> {
            String timeframe = chart.getKey().label();
            int known = all.size();
            for (Level l : chart.getValue().levels) {
                int same = 0;
                while (same < known && !isNear(all.get(same).price(), l.price, chart.getValue().beside())) {
                    same++;
                }
                if (same == known) {
                    all.add(new KeyLevels.Level((l.kind == Kind.TURN ? "PIVOT" : l.kind.name()) + " " + timeframe, l.price));
                } else if (!all.get(same).name().endsWith(" " + timeframe)) {
                    all.set(same, new KeyLevels.Level(all.get(same).name() + ", " + timeframe, all.get(same).price()));
                }
            }
        });
        return List.copyOf(all);
    }

    /** How close a turn can be to a price that is marked already, as a part of the price, before it has no line of its own. */
    public double beside() {
        return apart / 2;
    }

    private static boolean isNear(long a, long b, double apart) {
        return Math.abs(a - b) <= apart * Math.max(a, b);
    }

    /** How far the price goes in one candle, with the gap before it, as a part of the price. */
    private static double usual(List<Bar> bars) {
        double sum = 0;
        long before = bars.getFirst().close();
        for (Bar b : bars) {
            sum += (double) (Math.max(b.high(), before) - Math.min(b.low(), before)) / b.close();
            before = b.close();
        }
        return sum / bars.size();
    }

    /** The highest price before each fall by at least this move, and the lowest before each rise. */
    private static List<Turn> turns(List<Bar> bars, double move) {
        List<Turn> turns = new ArrayList<>();
        int high = 0;
        int low = 0;
        // Up is 1 and down is -1. At first it can be either.
        int direction = 0;
        for (int i = 1; i < bars.size(); i++) {
            Bar b = bars.get(i);
            // A candle that goes further is not also the one that turns back, because nothing says what came first within it.
            if (direction >= 0 && b.high() > bars.get(high).high()) {
                high = i;
            } else if (direction >= 0 && b.low() <= bars.get(high).high() * (1 - move)) {
                add(turns, high, bars.get(high).high(), move);
                direction = -1;
                low = i;
                continue;
            }
            if (direction <= 0 && b.low() < bars.get(low).low()) {
                low = i;
            } else if (direction <= 0 && b.high() * (1 - move) >= bars.get(low).low()) {
                add(turns, low, bars.get(low).low(), move);
                direction = 1;
                high = i;
            }
        }
        return turns;
    }

    /** Where the chart begins, nobody knows whether it turned. */
    private static void add(List<Turn> turns, int at, long price, double move) {
        if (at > 0) {
            turns.add(new Turn(at, price, move));
        }
    }

    private record Joined(Level level, double weight) {
    }

    /**
     * Makes one level of all turns in an area, highs with lows too: what stopped a rise often stops a fall later. Its price is
     * that of the largest turn there, or the highest of several that are about as large. It is not an average, because that would
     * be no candle's high or low. Small turns count little, but where the price stopped many times they add up.
     */
    private static List<Joined> join(Collection<Turn> turns, double apart, double large, int count) {
        List<Turn> left = new ArrayList<>(turns);
        left.sort(Comparator.comparingDouble(Turn::size).thenComparingLong(Turn::price).reversed());
        List<Joined> all = new ArrayList<>();
        while (!left.isEmpty()) {
            long price = left.getFirst().price;
            double weight = 0;
            List<Turn> others = new ArrayList<>();
            for (Turn t : left) {
                if (isNear(t.price, price, apart)) {
                    // The newest one counts twice as much as one from where the chart begins.
                    weight += Math.min(MOST_WEIGHT, t.size / large) * (1 + (double) t.at / count);
                } else {
                    others.add(t);
                }
            }
            all.add(new Joined(new Level(Kind.TURN, price), weight));
            left = others;
        }
        return all;
    }

    private static List<Level> strongest(Level high, Level low, long last, List<Joined> all, double apart) {
        List<Joined> between = all.stream().filter(j -> !isNear(j.level.price, high.price, apart) && !isNear(j.level.price, low.price, apart))
                .sorted(Comparator.comparingDouble(Joined::weight).reversed()).toList();
        List<Level> chosen = new ArrayList<>(List.of(low, high));
        for (boolean above : new boolean[]{false, true}) {
            between.stream().map(Joined::level).filter(l -> l.price > last == above).limit(EACH_SIDE - 1).forEach(chosen::add);
        }
        chosen.sort(Comparator.comparingLong(Level::price));
        return List.copyOf(chosen);
    }
}
