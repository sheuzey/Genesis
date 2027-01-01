package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A price history whose minutes only keep the prices that a second source has too. Schwab's candles also have trades that were
 * reported at an average price, which can be far from the market: on 2026-12-31 seven reports at 730.05 gave five candles of
 * SPY a wick of 7 dollars. Alpaca's leave those out, but have odd prices of their own at night, which Schwab's do not.
 *
 * <p>Days need no check: Schwab's have the official high and low.
 */
public final class CheckedPrices implements PriceHistory {

    /** The second source. */
    @FunctionalInterface
    public interface Check {
        /** All candles that begin from this moment until now. */
        List<Bar> since(String symbol, int size, Instant from) throws Exception;

        /** As in {@link PriceHistory#trades}. */
        default Trades trades(String symbol, Instant from, Instant to) throws Exception {
            return null;
        }
    }

    /** How much longer than the first source the second may take. A chart with a wrong wick is better than none. */
    private static final long PATIENCE = 5_000;

    private final PriceHistory prices;
    private final Check check;
    private final long patience;

    public CheckedPrices(PriceHistory prices, Check check) {
        this(prices, check, PATIENCE);
    }

    CheckedPrices(PriceHistory prices, Check check, long patience) {
        this.prices = prices;
        this.check = check;
        this.patience = patience;
    }

    @Override
    public List<Bar> minutes(String symbol, int size, Instant from) throws Exception {
        return read(symbol, size, from).bars();
    }

    @Override
    public Read read(String symbol, int size, Instant from) throws Exception {
        FutureTask<Map<Long, Bar>> second = new FutureTask<>(() -> check.since(symbol, size, from).stream()
                .collect(Collectors.toMap(Bar::time, Function.identity(), (a, b) -> b)));
        Thread.ofVirtual().start(second);
        try {
            List<Bar> bars = prices.minutes(symbol, size, from);
            try {
                Map<Long, Bar> others = second.get(patience, TimeUnit.MILLISECONDS);
                return new Read(bars.stream().map(b -> others.containsKey(b.time()) ? b.within(others.get(b.time())) : b).toList(), true);
            } catch (ExecutionException | TimeoutException e) {
                return new Read(bars, false);
            }
        } finally {
            second.cancel(true);
        }
    }

    @Override
    public Older older() {
        return prices.older();
    }

    /** Only the second source has them. */
    @Override
    public Trades trades(String symbol, Instant from, Instant to) throws Exception {
        return check.trades(symbol, from, to);
    }

    @Override
    public List<Bar> days(String symbol) throws Exception {
        return prices.days(symbol);
    }
}
