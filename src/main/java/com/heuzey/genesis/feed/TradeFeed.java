package com.heuzey.genesis.feed;

import java.util.List;
import java.util.Set;

/** A source of trades, with the quotes needed to color them. Neither call blocks. */
public interface TradeFeed extends AutoCloseable {

    /** Several listeners can follow the same symbol. Each first gets what is already known. */
    void subscribe(String symbol, TradeListener listener);

    /** The listener gets nothing more. */
    void unsubscribe(TradeListener listener);

    FeedInfo info();

    /** The halts of all stocks that are known: those that are on, and those that ended within the last few minutes. */
    default List<StockHalt> halts() {
        return List.of();
    }

    /**
     * Also follows the trades of many stocks that no window shows, as long as the windows do not suffer from it. This replaces
     * what was watched before. The listener gets the trades, and a state each time that they begin or stop.
     *
     * @param symbols empty to end it
     */
    default void watch(Set<String> symbols, TradeListener listener) {
    }

    /** True while the server does not answer, so what it sent last may be out of date. The connection may still come back by itself. */
    default boolean isSilent() {
        return false;
    }

    @Override
    void close();
}
