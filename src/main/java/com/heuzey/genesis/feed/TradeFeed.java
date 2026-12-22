package com.heuzey.genesis.feed;

/** A source of trades, with the quotes needed to color them. Neither call blocks. */
public interface TradeFeed extends AutoCloseable {

    /** Follows one symbol, replacing any earlier one. Its old listener gets nothing more. */
    void subscribe(String symbol, TradeListener listener);

    void unsubscribe(String symbol);

    FeedInfo info();

    @Override
    void close();
}
