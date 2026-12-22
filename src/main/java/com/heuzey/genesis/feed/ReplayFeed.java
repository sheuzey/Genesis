package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** A made-up market for testing the display. Every ten seconds, 5,000 trades arrive within one second. */
public final class ReplayFeed implements TradeFeed {

    public static final int BURST = 5_000;
    private static final int TICK_MS = 2;
    private static final int CYCLE_TICKS = 10_000 / TICK_MS;
    private static final int BURST_TICKS = 1_000 / TICK_MS;
    private static final int DEPTH_TICKS = 50 / TICK_MS;
    private static final int LEVELS = 40;
    private static final String[] EXCHANGES = {"V", "Q", "P", "N", "K", "Z", "D"};

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("replay").factory());
    private final Random random = new Random(7);
    private volatile TradeListener listener;
    private volatile String symbol;
    private long id;
    private long tick;
    private long cents = 10_000;
    private long lastCents = cents;
    private long volume;
    private volatile DepthListener depthListener;
    private volatile String depthSymbol;
    /** Resting size by price in cents, one map per book, so depth changes gradually. */
    private final List<Map<Long, Long>> resting = List.of(new HashMap<>(), new HashMap<>());
    private long depthTick;

    public ReplayFeed() {
        timer.scheduleAtFixedRate(() -> {
            tick();
            depthTick();
        }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void subscribe(String newSymbol, TradeListener newListener) {
        timer.execute(() -> {
            symbol = newSymbol;
            listener = newListener;
            tick = 0;
            newListener.on(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        });
    }

    @Override
    public void unsubscribe(String oldSymbol) {
        timer.execute(() -> {
            if (oldSymbol.equals(symbol)) {
                listener = null;
            }
        });
    }

    @Override
    public FeedInfo info() {
        return FeedInfo.REPLAY;
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }

    /** Three symbols act differently, to try the short selling rules: HARD, NOSHORT and SSR. */
    private static DepthListener.Shorting shorting(String symbol) {
        return new DepthListener.Shorting(symbol, switch (symbol) {
            case "HARD" -> DepthListener.Borrow.HARD;
            case "NOSHORT" -> DepthListener.Borrow.NONE;
            default -> DepthListener.Borrow.EASY;
        }, symbol.equals("HARD") ? new BigDecimal("18.5") : null, symbol.equals("SSR"));
    }

    /** Depth around the same prices the trades print at. */
    public DepthFeed depth() {
        return new DepthFeed() {
            @Override
            public void subscribe(String newSymbol, DepthListener newListener) {
                timer.execute(() -> {
                    depthSymbol = newSymbol;
                    depthListener = newListener;
                    newListener.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
                    newListener.onShorting(shorting(newSymbol));
                });
            }

            @Override
            public void unsubscribe(String oldSymbol) {
                timer.execute(() -> {
                    if (oldSymbol.equals(depthSymbol)) {
                        depthListener = null;
                    }
                });
            }

            @Override
            public void close() {
                depthListener = null;
            }
        };
    }

    private void depthTick() {
        DepthListener to = depthListener;
        if (to == null || depthTick++ % DEPTH_TICKS != 0) {
            return;
        }
        String[] names = {"NYSE_BOOK", "NASDAQ_BOOK"};
        for (int b = 0; b < names.length; b++) {
            Map<Long, Long> sizes = resting.get(b);
            sizes.keySet().removeIf(p -> Math.abs(p - cents) > 2 * LEVELS);
            List<DepthListener.Level> bids = new ArrayList<>();
            List<DepthListener.Level> asks = new ArrayList<>();
            for (int i = 1; i <= LEVELS; i++) {
                bids.add(level(sizes, cents - i));
                asks.add(level(sizes, cents + i));
            }
            to.onBook(new DepthListener.Book(names[b], depthSymbol, bids, asks, Arrival.now()));
        }
        to.onTop(new DepthListener.Top(depthSymbol, (cents - 1) * 100, (cents + 1) * 100, lastCents * 100, volume, Arrival.now()));
    }

    private DepthListener.Level level(Map<Long, Long> sizes, long price) {
        long size = sizes.computeIfAbsent(price, p -> 100L * (1 + random.nextInt(price % 5 == 0 ? 40 : 15)));
        if (random.nextInt(12) == 0) {
            size = Math.max(100, size + 100L * (random.nextInt(7) - 3));
            sizes.put(price, size);
        }
        return new DepthListener.Level(price * 100, size);
    }

    private void tick() {
        TradeListener to = listener;
        if (to == null) {
            return;
        }
        long phase = tick++ % CYCLE_TICKS;
        // Two quiet seconds first, then the burst, then quiet again.
        boolean burst = phase >= 2 * BURST_TICKS && phase < 3 * BURST_TICKS;
        int trades = burst ? BURST / BURST_TICKS : phase % 25 == 0 ? 1 : 0;
        for (int i = 0; i < trades; i++) {
            if (random.nextInt(4) == 0) {
                cents += random.nextInt(3) - 1;
                to.on(new FeedEvent.Quote(symbol, price(cents - 1), price(cents + 1)));
            }
            String exchange = EXCHANGES[random.nextInt(EXCHANGES.length)];
            BigDecimal size = BigDecimal.valueOf(random.nextInt(5) == 0 ? 1 + random.nextInt(99) : 100L * (1 + random.nextInt(20)));
            lastCents = cents + random.nextInt(3) - 1;
            volume += size.longValue();
            to.on(new FeedEvent.Trade(symbol, ++id, exchange, price(lastCents), size,
                    Set.of("@"), Instant.now(), Arrival.now()));
            if (id % 97 == 0) {
                to.on(new FeedEvent.Cancel(symbol, exchange, id));
            } else if (id % 61 == 0) {
                to.on(new FeedEvent.Correction(symbol, exchange, id, id + 1_000_000_000L, price(cents), size, Set.of("@")));
            }
        }
    }

    private static BigDecimal price(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }
}
