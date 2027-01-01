package com.heuzey.genesis.scanner;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Notices the moment at which a stock starts to run: it is up a lot within a few minutes, and trades much faster than usual. It
 * looks at every single trade, so there is nothing to wait for. One feed thread writes, and any thread reads.
 *
 * <p>The numbers that the user cannot change were tried on all trades of 2026-12-30 and 2026-12-31. With a rise of 5% within 2
 * minutes and $1 to $20 they give about 250 new runs a day, a third of them before 10 AM.
 */
public final class Runs {

    /**
     * What counts as a run.
     *
     * @param rise    in percent, from the lowest price within that time
     * @param minutes how far back that goes
     * @param lowest  the price has to be from this one, in {@link com.heuzey.genesis.feed.Px} units
     * @param highest to this one, or 0 if that does not matter
     */
    public record Rule(double rise, int minutes, long lowest, long highest) {

        boolean takes(long price) {
            return price >= lowest && (highest == 0 || price <= highest);
        }
    }

    /**
     * One stock that runs, or did so lately.
     *
     * @param since  when it began
     * @param price  the newest one, in {@link com.heuzey.genesis.feed.Px} units
     * @param rise   how much it is up within the time of the rule, in percent
     * @param shares how many traded within that time
     * @param isOn   false once less than half of the rise that the rule asks for is left
     * @param lastOn when it last was
     */
    public record Run(String symbol, Instant since, long price, double rise, long shares, boolean isOn, Instant lastOn) {
    }

    /** How long a stock stays in the list after its run. */
    static final Duration LISTED = Duration.ofMinutes(30);
    /** After this long without one, a run is news again. */
    static final Duration QUIET = Duration.ofMinutes(10);
    /** In seconds. Prices are kept in steps of this length. */
    private static final int STEP = 2;
    /** A few trades that go back and forth between the bid and the ask are no run. */
    private static final int LEAST_TRADES = 10;
    /** In dollars. A stock with less than this is hard to buy and sell. */
    private static final long LEAST_MONEY = 20_000;
    /** How many times faster than on a usual day it has to trade. */
    private static final int PACE = 5;
    private static final int SECONDS_IN_DAY = 23_400;
    /** Of {@link com.heuzey.genesis.feed.Px} units in a dollar. */
    private static final double DOLLAR = 10_000;

    private static final class Track {
        private final String symbol;
        private final Rule rule;
        /** What has to trade within the time of the rule. */
        private final double least;
        /** By time in steps, and from the start again after the last one. */
        private final long[] lows;
        private final long[] shares;
        private final int[] trades;
        private long step = Long.MIN_VALUE;
        /** The last three that count, newest first. */
        private final long[] last = new long[3];
        private long price;
        private volatile Run run;

        Track(String symbol, long usualVolume, long price, Rule rule) {
            this.symbol = symbol;
            this.rule = rule;
            this.price = price;
            lows = new long[rule.minutes * 60 / STEP];
            shares = new long[lows.length];
            trades = new int[lows.length];
            least = (double) PACE * usualVolume * rule.minutes * 60 / SECONDS_IN_DAY;
            Arrays.fill(last, price);
            Arrays.fill(lows, price);
        }

        /** Returns true if a run begins, and there was none lately. */
        boolean trade(long tradePrice, long size, boolean setsLast, Instant at) {
            long now = Math.floorDiv(at.getEpochSecond(), STEP);
            if (step != Long.MIN_VALUE && now <= step - lows.length) {
                return false;
            }
            // While nobody traded it, a stock kept its price.
            for (long s = Math.max(step + 1, now - lows.length + 1); s <= now; s++) {
                int i = index(s);
                lows[i] = price;
                shares[i] = 0;
                trades[i] = 0;
            }
            step = Math.max(step, now);
            int i = index(now);
            shares[i] += size;
            trades[i]++;
            if (setsLast) {
                last[2] = last[1];
                last[1] = last[0];
                last[0] = tradePrice;
                price = middle(last[0], last[1], last[2]);
                lows[i] = Math.min(lows[i], price);
            }
            return look(at);
        }

        /** Goes on from this price after a break. When the stock got there is not known, so it counts as if it was there since the last trade that came. */
        void restart(long newest) {
            price = newest;
            Arrays.fill(last, newest);
            if (step == Long.MIN_VALUE) {
                Arrays.fill(lows, newest);
            }
        }

        /** So that a single odd price changes nothing. */
        private static long middle(long a, long b, long c) {
            return Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
        }

        private int index(long s) {
            return (int) Math.floorMod(s, (long) lows.length);
        }

        private boolean look(Instant at) {
            long low = price;
            long all = 0;
            int count = 0;
            for (int i = 0; i < lows.length; i++) {
                low = Math.min(low, lows[i]);
                all += shares[i];
                count += trades[i];
            }
            double rise = 100.0 * (price - low) / low;
            Run before = run;
            boolean was = before != null && before.isOn;
            boolean is = rule.takes(price) && (was ? rise >= rule.rise / 2 : rise >= rule.rise && count >= LEAST_TRADES && all >= least && all * (price / DOLLAR) >= LEAST_MONEY);
            if (!is && before == null) {
                return false;
            }
            boolean isNew = before == null || !before.lastOn.isAfter(at.minus(QUIET));
            // After a short break it is still the same run.
            boolean goesOn = !is || !isNew && (was || before.lastOn.isAfter(at.minus(Duration.ofMinutes(rule.minutes))));
            run = new Run(symbol, goesOn ? before.since : at, price, rise, all, is, is ? at : before.lastOn);
            return is && isNew;
        }
    }

    private final Consumer<Run> onNew;
    private final Map<String, Track> tracks = new ConcurrentHashMap<>();
    private volatile Rule rule;

    /** @param onNew hears of each run of a stock that had none lately, on the thread of the trades */
    public Runs(Consumer<Run> onNew) {
        this.onNew = onNew;
    }

    /**
     * Follows these stocks and no others. Those that it follows already keep what is known of them, unless the rule changes.
     *
     * @param stocks the newest price of each
     * @param next   null only without stocks
     */
    void follow(Map<Listing, Long> stocks, Rule next) {
        if (!Objects.equals(rule, next)) {
            rule = next;
            tracks.clear();
        }
        Set<String> symbols = new HashSet<>();
        stocks.forEach((l, price) -> {
            symbols.add(l.symbol());
            if (price > 0) {
                tracks.computeIfAbsent(l.symbol(), s -> new Track(s, l.usualVolume(), price, next));
            }
        });
        tracks.keySet().retainAll(symbols);
    }

    /**
     * For after a break, before the next trade: what a stock did meanwhile is no jump.
     *
     * @param prices the newest ones, by symbol
     */
    void restart(Map<String, Long> prices) {
        tracks.forEach((symbol, track) -> {
            Long newest = prices.get(symbol);
            if (newest != null && newest > 0) {
                track.restart(newest);
            }
        });
    }

    /** Forgets all prices and runs. */
    void clear() {
        rule = null;
        tracks.clear();
    }

    /**
     * Call it for each trade that took place at the market, in their order.
     *
     * @param setsLast false for one that leaves the last price as it is, such as an odd lot
     */
    void trade(String symbol, long price, long size, boolean setsLast, Instant at) {
        Track track = tracks.get(symbol);
        if (track != null && price > 0 && track.trade(price, size, setsLast, at)) {
            onNew.accept(track.run);
        }
    }

    /** Those that run, or did so lately, newest first. */
    List<Run> list(Instant now) {
        return tracks.values().stream().map(t -> t.run).filter(r -> r != null && r.lastOn.isAfter(now.minus(LISTED)))
                .sorted(Comparator.comparing(Run::since).reversed().thenComparing(Run::symbol)).toList();
    }
}
