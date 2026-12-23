package com.heuzey.genesis.feed;

import java.time.Instant;

/** A source of depth and top-of-book quotes. Neither call blocks. */
public interface DepthFeed extends AutoCloseable {

    /** Several listeners can follow the same symbol. Each first gets what is already known. */
    void subscribe(String symbol, DepthListener listener);

    /** The listener gets nothing more. */
    void unsubscribe(DepthListener listener);

    @Override
    void close();

    /** A stand-in for symbols that have no depth, such as Alpaca's test symbol. */
    static DepthFeed none(String why) {
        return new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                listener.onState(new FeedEvent.State(FeedEvent.Status.FAILED, why, Instant.now()));
            }

            @Override
            public void unsubscribe(DepthListener listener) {
            }

            @Override
            public void close() {
            }
        };
    }
}
