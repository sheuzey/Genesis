package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Made-up trades for testing the display: every ten seconds, 5,000 arrive within one second. */
public final class ReplayFeed implements TradeFeed {

    public static final int BURST = 5_000;
    private static final int TICK_MS = 2;
    private static final int CYCLE_TICKS = 10_000 / TICK_MS;
    private static final int BURST_TICKS = 1_000 / TICK_MS;
    private static final String[] EXCHANGES = {"V", "Q", "P", "N", "K", "Z", "D"};

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("replay").factory());
    private final Random random = new Random(7);
    private volatile TradeListener listener;
    private volatile String symbol;
    private long id;
    private long tick;
    private long cents = 10_000;

    public ReplayFeed() {
        timer.scheduleAtFixedRate(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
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
            to.on(new FeedEvent.Trade(symbol, ++id, exchange, price(cents + random.nextInt(3) - 1), size,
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
