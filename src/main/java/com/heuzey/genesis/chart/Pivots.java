package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The prices where the stock stopped or turned, found in its candles. Each is exactly the high or the low of a candle, never of
 * its body. How large a move makes a turn follows from the candles, so a quiet stock and a wild one, and candles of a minute and
 * of a day, all get about as many.
 *
 * @param levels the strongest first
 * @param apart  how close two of them can be, as a part of the price. What is closer is one area, and has one level
 */
public record Pivots(List<Level> levels, double apart) {

    /**
     * @param price    in {@link com.heuzey.genesis.feed.Px} units
     * @param from     the candles that it was found in, the longest first
     * @param strength grows with the largest move that turned there, and with the shares of its candle
     */
    public record Level(long price, List<Timeframe> from, double strength) {

        private static final Comparator<Level> STRONGEST = Comparator.comparingDouble(Level::strength).thenComparingLong(Level::price).reversed();

        /** Such as PIVOT 1D, 5m. */
        public String name() {
            return "PIVOT " + from.stream().map(Timeframe::label).collect(Collectors.joining(", "));
        }
    }

    public static final Pivots NONE = new Pivots(List.of(), 0);

    /** Days in a year and in five. The levels of these and of all years together are those of a stock. */
    private static final int[] YEARS = {250, 1_250, Integer.MAX_VALUE};
    /** At most so many above the last price, and as many below it. */
    static final int EACH_SIDE = 5;
    /** With fewer candles nothing can be called a turn. */
    private static final int LEAST = 10;
    /** The smallest turn takes a move of so many usual candles. */
    private static final double CANDLES = 2;
    /** The large turns are about this many. What they take is the measure for all others. */
    private static final int LARGE_TURNS = 40;
    private static final double STEP = 1.15;
    /** Turns that are closer together than this part of a large turn's move are at the same level. */
    private static final double SAME = 0.2;
    /** So are those that are closer than this part of the way from the lowest price to the highest: one line for each area, and not several next to each other. */
    private static final double CLOSE = 0.07;
    /** A huge turn counts no more than so many large ones. */
    private static final double MOST_WEIGHT = 3;
    /** Of several turns at similar prices, those with at least this part of the most shares have about as many. */
    private static final double ALIKE = 0.8;

    /**
     * @param at     the place of its candle
     * @param volume of that candle
     * @param size   the largest move, as a part of the price, with which it still is a turn
     */
    private record Turn(int at, long price, long volume, double size) {

        private static final Comparator<Turn> LARGEST = Comparator.comparingDouble(Turn::size).thenComparingLong(Turn::price).reversed();
    }

    /**
     * Those of all years. One measure for all of them would not do: with forty years in it the levels of this year would be one
     * area. So the last year has its own levels, close together, and the years before add the large ones.
     *
     * @param days as far back as they go, oldest first, and only those that are over
     */
    public static Pivots ofDays(List<Bar> days) {
        List<Pivots> all = new ArrayList<>();
        for (int count : YEARS) {
            all.add(of(Timeframe.DAY, days.subList(Math.max(0, days.size() - count), days.size()), count >= days.size()));
            if (count >= days.size()) {
                break;
            }
        }
        return join(all);
    }

    /** @param bars oldest first, and only those that are over: the newest one still moves */
    public static Pivots of(Timeframe timeframe, List<Bar> bars) {
        return of(timeframe, bars, false);
    }

    /** @param isWhole whether nothing came before these candles. Then the first one can be a turn, and the highest and the lowest turn always have a level */
    private static Pivots of(Timeframe timeframe, List<Bar> bars, boolean isWhole) {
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
                if (t.at == 0 && !isWhole) {
                    // Nobody knows whether the price turned there.
                    continue;
                }
                // A candle can have both a high and a low that count.
                turns.put(t.price == bars.get(t.at).high() ? t.at : -1L - t.at, t);
                count++;
            }
            if (large == 0 && count <= LARGE_TURNS) {
                large = move;
            }
        }
        // In percent and not in dollars: a stock that fell from $250 to $5 has its levels around $5 closer together.
        double range = Math.log((double) bars.stream().mapToLong(Bar::high).max().orElseThrow() / bars.stream().mapToLong(Bar::low).min().orElseThrow());
        double apart = Math.max(SAME * large, CLOSE * range);
        List<Area> areas = areas(turns.values(), apart, large, bars);
        LongSummaryStatistics ends = areas.stream().mapToLong(Area::price).summaryStatistics();
        areas.sort(Comparator.comparing((Area a) -> isWhole && (a.price == ends.getMax() || a.price == ends.getMin())).thenComparingDouble(Area::weight).reversed());
        long last = bars.getLast().close();
        return new Pivots(Stream.of(false, true).flatMap(above -> areas.stream().filter(a -> a.price > last == above).limit(EACH_SIDE))
                .map(a -> new Level(a.price, List.of(timeframe), a.strength)).sorted(Level.STRONGEST).toList(), apart);
    }

    /**
     * All of these together, as close to each other as the closest of them can be. Where several have a level in the same area
     * there is one, at the price of the first.
     */
    public static Pivots join(List<Pivots> all) {
        double apart = all.stream().filter(p -> !p.levels.isEmpty()).mapToDouble(Pivots::apart).min().orElse(0);
        List<Level> joined = new ArrayList<>();
        for (Pivots p : all) {
            List<Level> known = List.copyOf(joined);
            for (Level l : p.levels) {
                Level near = known.stream().filter(k -> isNear(k.price, l.price, apart)).min(Comparator.comparingLong(k -> Math.abs(k.price - l.price))).orElse(null);
                if (near == null) {
                    joined.add(l);
                } else {
                    joined.replaceAll(k -> k.price != near.price ? k : new Level(k.price, Stream.concat(k.from.stream(), l.from.stream()).distinct().sorted(Comparator.reverseOrder()).toList(),
                            Math.max(k.strength, l.strength)));
                }
            }
        }
        return new Pivots(joined.stream().sorted(Level.STRONGEST).toList(), apart);
    }

    /** Those without one of these prices right next to them. */
    public Pivots without(Collection<Long> prices) {
        return new Pivots(levels.stream().filter(l -> prices.stream().noneMatch(p -> isNear(p, l.price, beside()))).toList(), apart);
    }

    /** How close one can be to a price that is marked already, as a part of the price, before it has no line of its own. */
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
                turns.add(new Turn(high, bars.get(high).high(), bars.get(high).volume(), move));
                direction = -1;
                low = i;
                continue;
            }
            if (direction <= 0 && b.low() < bars.get(low).low()) {
                low = i;
            } else if (direction <= 0 && b.high() * (1 - move) >= bars.get(low).low()) {
                turns.add(new Turn(low, bars.get(low).low(), bars.get(low).volume(), move));
                direction = 1;
                high = i;
            }
        }
        return turns;
    }

    private record Area(long price, double weight, double strength) {
    }

    /**
     * Puts all turns in an area together, highs with lows too: what stopped a rise often stops a fall later. Its price is that of
     * the turn with the most shares there, and if several have about as many, of the largest of them, or the highest. It is not an
     * average, because that would be no candle's high or low. Small turns count little, but where the price stopped many times
     * they add up.
     */
    private static List<Area> areas(Collection<Turn> turns, double apart, double large, List<Bar> bars) {
        double usual = bars.stream().mapToLong(Bar::volume).average().orElse(0);
        // A candle with the usual number of shares has 2, one with 3 times as many 3, and one with 7 times as many 4.
        ToDoubleFunction<Turn> busy = t -> usual == 0 ? 1 : 1 + Math.log(1 + t.volume / usual) / Math.log(2);
        List<Turn> left = new ArrayList<>(turns);
        left.sort(Turn.LARGEST);
        List<Area> all = new ArrayList<>();
        while (!left.isEmpty()) {
            Turn largest = left.getFirst();
            List<Turn> there = left.stream().filter(t -> isNear(t.price, largest.price, apart)).toList();
            long most = there.stream().mapToLong(Turn::volume).max().orElseThrow();
            // They are still from the largest to the smallest.
            Turn best = there.stream().filter(t -> t.volume >= ALIKE * most).findFirst().orElseThrow();
            double weight = 0;
            double strength = 0;
            List<Turn> others = new ArrayList<>();
            for (Turn t : left) {
                if (isNear(t.price, best.price, apart)) {
                    // The newest one counts twice as much as the oldest.
                    weight += Math.min(MOST_WEIGHT, t.size / large) * busy.applyAsDouble(t) * (1 + (double) t.at / bars.size());
                    strength = Math.max(strength, t.size * busy.applyAsDouble(t));
                } else {
                    others.add(t);
                }
            }
            all.add(new Area(best.price, weight, strength));
            left = others;
        }
        return all;
    }
}
