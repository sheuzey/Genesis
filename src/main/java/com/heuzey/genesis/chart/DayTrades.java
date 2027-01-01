package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Print;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeListener;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Executor;

/**
 * Today's trades of one stock: candles of ten seconds, and the shares at each price. The trades from before come from the
 * history, newest first, and then the live ones add to them. Both are kept in slots of ten seconds, and a slot always comes
 * from only one of the two, so no trade can count twice. What is read from the history replaces what was there.
 *
 * <p>Feed threads write and the UI thread reads.
 */
public final class DayTrades implements TradeListener {

    /** The length of a slot and a candle. */
    static final int SECONDS = 10;
    /** After this long the history should have all trades of a moment. */
    private static final int SETTLED = 3;
    private static final long RETRY = 10;
    /** Older candles only change this often, in seconds, because a chart then has to be drawn from the start. */
    private static final int BLOCK = 1_800;
    /** The same while they are read. */
    private static final int BUILD_EVERY = 2;

    /** What took place in ten seconds. All shares count for their price, but only some trades for the candle's. */
    private static final class Slot {
        /** Null before the first trade that counts as a last price. */
        private Bar bar;
        /** Shares from before that one, and what was paid for them. */
        private long early;
        private long paid;
        private final Map<Long, Long> shares = new HashMap<>();

        void add(long time, long price, long size, boolean setsLast, boolean atMarket) {
            long counted = atMarket ? size : 0;
            if (counted > 0) {
                shares.merge(price, counted, Long::sum);
            }
            if (setsLast) {
                bar = bar == null ? Bar.first(time, price, counted).with(early, paid) : bar.trade(price, counted);
            } else if (bar != null) {
                bar = bar.with(counted, counted * price);
            } else {
                early += counted;
                paid += counted * price;
            }
        }
    }

    /**
     * Something to read from the history. All are the start of a slot, in seconds since 1970.
     *
     * @param to    the first slot that does not belong to it
     * @param after not before this moment
     */
    private record Range(long from, long to, long after) {
    }

    private final String symbol;
    private final PriceHistory history;
    private final Clock clock;
    private final Executor background;

    private final TreeMap<Long, Slot> slots = new TreeMap<>();
    private final TreeMap<Long, Long> byPrice = new TreeMap<>();
    private final List<Range> missing = new ArrayList<>();
    private LocalDate day;
    private boolean live;
    /** From this slot on the live trades count. */
    private long counts;
    /** From this slot on nothing is sure after a break. */
    private long broken;
    private boolean reading;
    private long next;
    private String failure;
    /** Whether the history has no trades at all. */
    private boolean isNone;
    private volatile long version;

    /** The candles before the newest block, or null before the first answer. It stays the same object until it changes. */
    private List<Bar> past;
    private long pastTo;
    private long pastBuilt;
    private boolean pastIsOld;

    public DayTrades(String symbol, PriceHistory history) {
        this(symbol, history, Clock.systemUTC(), task -> Thread.ofVirtual().start(task));
    }

    DayTrades(String symbol, PriceHistory history, Clock clock, Executor background) {
        this.symbol = symbol;
        this.history = history;
        this.clock = clock;
        this.background = background;
        day = Timeframe.date(now());
        broken = Timeframe.midnight(day);
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    private static long slot(long time) {
        return Math.floorDiv(time, SECONDS) * SECONDS;
    }

    /** Changes whenever anything here does. */
    public long version() {
        return version;
    }

    /** Starts whatever has to be read. Call it a few times a second. */
    public synchronized void tick() {
        long now = now();
        if (!Timeframe.date(now).equals(day)) {
            day = Timeframe.date(now);
            slots.clear();
            byPrice.clear();
            missing.clear();
            past = null;
            reading = false;
            next = 0;
            broken = Timeframe.midnight(day);
            if (live) {
                begin(now);
            }
            version++;
        }
        read(now);
    }

    /** The live trades count from the next whole slot on. What came before that is in the history, a moment later. */
    private void begin(long now) {
        long slot = slot(now);
        if (broken < slot) {
            missing.add(new Range(broken, slot, 0));
        }
        // The live trades of this slot are a first picture of it. The one before it may be too new for the history.
        counts = slot;
        missing.add(new Range(slot - SECONDS, slot + SECONDS, slot + SECONDS + SETTLED));
    }

    private void read(long now) {
        if (!live || reading || now < next) {
            return;
        }
        Range range = missing.stream().filter(r -> r.after <= now).max(Comparator.comparing(Range::to)).orElse(null);
        if (range == null) {
            return;
        }
        reading = true;
        LocalDate asked = day;
        background.execute(() -> {
            PriceHistory.Trades found = null;
            String wrong = null;
            try {
                found = history.trades(symbol, Instant.ofEpochSecond(range.from), Instant.ofEpochSecond(range.to));
            } catch (Exception e) {
                wrong = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            synchronized (this) {
                if (!asked.equals(day)) {
                    return;
                }
                reading = false;
                failure = wrong;
                version++;
                if (wrong != null) {
                    next = now() + RETRY;
                } else if (found == null) {
                    isNone = true;
                    missing.clear();
                } else {
                    take(range, found);
                    // At once, because a busy day has many pages.
                    read(now());
                }
            }
        });
    }

    private void take(Range range, PriceHistory.Trades found) {
        List<Print> prints = found.prints();
        // The oldest slot can be cut off in the middle, so the next page brings it again.
        long from = found.isWhole() || prints.isEmpty() ? range.from : slot(prints.getLast().time()) + SECONDS;
        missing.remove(range);
        if (from > range.from) {
            missing.add(new Range(range.from, from, 0));
        }
        SortedMap<Long, Slot> old = slots.subMap(from, Math.max(from, range.to));
        old.values().forEach(s -> s.shares.forEach((price, shares) -> byPrice.merge(price, -shares, (a, b) -> a + b == 0 ? null : a + b)));
        old.clear();
        for (Print p : prints.reversed()) {
            long slot = slot(p.time());
            if (slot >= from && slot < range.to) {
                add(slot, p.price(), p.shares(), p.setsLast(), p.atMarket());
            }
        }
        counts = Math.max(counts, range.to);
        pastIsOld = true;
    }

    private void add(long slot, long price, long shares, boolean setsLast, boolean atMarket) {
        slots.computeIfAbsent(slot, s -> new Slot()).add(slot, price, shares, setsLast, atMarket);
        if (atMarket && shares > 0) {
            byPrice.merge(price, shares, Long::sum);
        }
    }

    @Override
    public synchronized void on(FeedEvent event) {
        if (event instanceof FeedEvent.State s) {
            boolean was = live;
            live = s.status() == FeedEvent.Status.LIVE;
            long now = now();
            if (live && !was) {
                begin(now);
            } else if (was && !live) {
                // It takes some seconds to notice a break, or hours if the Mac slept.
                broken = Math.max(Timeframe.midnight(day), slot(slots.isEmpty() ? now : Math.min(now, slots.lastKey())) - SECONDS);
            }
            version++;
        } else if (event instanceof FeedEvent.Trade t && live) {
            long slot = slot(t.time().getEpochSecond());
            if (slot >= counts && Timeframe.date(slot).equals(day)) {
                add(slot, Px.of(t.price()), t.size().longValue(), t.setsLast(), t.atMarket());
                version++;
            }
        }
    }

    /** Whether nothing is missing since midnight, apart from the last few seconds. */
    public synchronized boolean isWhole() {
        return live && !isNone && missing.stream().noneMatch(r -> r.after == 0);
    }

    /** The shares that changed hands today at prices from the lowest to the highest, both included, in {@link Px} units. */
    public synchronized Map<Long, Long> shares(long lowest, long highest) {
        return highest < lowest ? Map.of() : new HashMap<>(byPrice.subMap(lowest, true, highest, true));
    }

    // Candles

    /** All but the newest, or null while there are none yet. It stays the same object until older ones change. */
    synchronized List<Bar> past() {
        boolean first = past == null;
        if (first && slots.isEmpty() && !isNone && failure == null && !isWhole()) {
            return null;
        }
        long now = now();
        long to = slots.isEmpty() ? now : Math.floorDiv(slots.lastKey(), BLOCK) * BLOCK;
        if (first || to != pastTo || pastIsOld && (isWhole() || now >= pastBuilt + BUILD_EVERY)) {
            pastTo = to;
            pastBuilt = now;
            pastIsOld = false;
            past = bars(slots.headMap(to));
        }
        return past;
    }

    /** The ones after {@link #past}. */
    synchronized List<Bar> newest() {
        return past == null ? List.of() : bars(slots.tailMap(pastTo));
    }

    private static List<Bar> bars(SortedMap<Long, Slot> from) {
        return from.values().stream().map(s -> s.bar).filter(b -> b != null).toList();
    }

    /** When the first candle begins, or null without one. */
    synchronized Long first() {
        return slots.isEmpty() ? null : slots.firstKey();
    }

    /** Why there are no candles, or null. */
    synchronized String failure() {
        return isNone ? "This feed has no candles of ten seconds" : failure;
    }
}
