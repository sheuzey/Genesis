package com.heuzey.genesis.feed;

/** A source of trades, with the quotes needed to color them. Neither call blocks. */
public interface TradeFeed extends AutoCloseable {

    /** Several listeners can follow the same symbol. Each first gets what is already known. */
    void subscribe(String symbol, TradeListener listener);

    /** The listener gets nothing more. */
    void unsubscribe(TradeListener listener);

    FeedInfo info();

    @Override
    void close();
}
