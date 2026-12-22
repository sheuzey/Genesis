package com.heuzey.genesis.feed;

/** A source of depth and top-of-book quotes. Neither call blocks. */
public interface DepthFeed extends AutoCloseable {

    /** Follows one symbol, replacing any earlier one. Its old listener gets nothing more. */
    void subscribe(String symbol, DepthListener listener);

    void unsubscribe(String symbol);

    @Override
    void close();

    /** A stand-in for symbols that have no depth, such as Alpaca's test symbol. */
    static DepthFeed none(String why) {
        return new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                listener.onState(new FeedEvent.State(FeedEvent.Status.FAILED, why, java.time.Instant.now()));
            }

            @Override
            public void unsubscribe(String symbol) {
            }

            @Override
            public void close() {
            }
        };
    }
}
