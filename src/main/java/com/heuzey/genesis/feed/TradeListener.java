package com.heuzey.genesis.feed;

/** Receives events on a feed thread. It must return quickly and must not touch the UI. */
@FunctionalInterface
public interface TradeListener {

    void on(FeedEvent event);
}
