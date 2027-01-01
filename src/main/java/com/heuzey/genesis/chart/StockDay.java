package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.TradeFeed;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** What the charts and the ladder of a window share about its stock. For the UI thread only. */
public final class StockDay {

    private final TradeFeed trades;
    private final DepthFeed depth;
    private final PriceHistory history;
    /** Null without a symbol. */
    private Candles candles;
    /** Null without a symbol, and on a feed that does not have every trade. */
    private DayTrades dayTrades;
    /** Whether those are followed. A busy stock has a million trades a day, so only if somebody wants them. */
    private boolean following;
    private boolean wantsTrades;
    private KeyLevels levels = KeyLevels.NONE;
    private long usualVolume;

    /** @param history null on a feed that has none */
    public StockDay(TradeFeed trades, DepthFeed depth, PriceHistory history) {
        this.trades = trades;
        this.depth = depth;
        this.history = history;
    }

    /** @param symbol null for none */
    public void load(String symbol) {
        Candles oldCandles = candles;
        DayTrades oldTrades = dayTrades;
        candles = null;
        dayTrades = null;
        following = false;
        levels = KeyLevels.NONE;
        usualVolume = 0;
        if (symbol != null) {
            dayTrades = trades.info().hasEveryTrade() ? new DayTrades(symbol, history) : null;
            candles = new Candles(symbol, history, dayTrades);
            depth.subscribe(symbol, candles);
            if (trades.info().hasEveryExchange()) {
                trades.subscribe(symbol, candles);
            }
            followTrades();
        }
        // The old ones last, so loading the same symbol again keeps its subscription.
        if (oldCandles != null) {
            depth.unsubscribe(oldCandles);
            trades.unsubscribe(oldCandles);
        }
        if (oldTrades != null) {
            trades.unsubscribe(oldTrades);
        }
    }

    private void followTrades() {
        if (wantsTrades && dayTrades != null && !following) {
            following = true;
            trades.subscribe(candles.symbol(), dayTrades);
        }
    }

    public void close() {
        load(null);
    }

    /**
     * Starts whatever has to be read. Call it a few times a second.
     *
     * @param charts what the charts show, and how far back
     * @param shares whether somebody wants the shares at each price
     */
    public void tick(Collection<Map.Entry<Timeframe, Span>> charts, boolean shares) {
        wantsTrades = shares || charts.stream().anyMatch(c -> c.getKey() == Timeframe.S10);
        if (candles == null) {
            return;
        }
        followTrades();
        List<Map.Entry<Timeframe, Span>> wanted = new ArrayList<>(charts);
        // For the pivots, which do not depend on how far back a chart goes.
        charts.forEach(c -> wanted.add(Map.entry(c.getKey(), Span.usual(c.getKey()))));
        // For the pivots too, and for the prices of the day before.
        wanted.add(Map.entry(Timeframe.DAY, Span.usual(Timeframe.DAY)));
        candles.tick(wanted);
        levels = candles.levels();
        usualVolume = candles.usualVolume();
        if (following) {
            dayTrades.tick();
        }
    }

    /** Null without a symbol. */
    public Candles candles() {
        return candles;
    }

    /** Null without a symbol, and on a feed that does not have every trade. */
    public DayTrades trades() {
        return dayTrades;
    }

    public KeyLevels levels() {
        return levels;
    }

    /** The shares of a usual day, or 0 while that is not known. */
    public long usualVolume() {
        return usualVolume;
    }
}
