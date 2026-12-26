package com.heuzey.genesis.feed;

import java.time.Instant;

/** A source of news by stock. No call blocks. */
public interface NewsFeed {

    /** Called on a feed thread. */
    interface Listener {
        /** The recent ones come first, in any order, and then each new one. The same one can come again. */
        void onHeadline(Headline headline);

        void onState(FeedEvent.State state);
    }

    /** Several listeners can follow the same symbol. Each first gets what is already known. */
    void subscribe(String symbol, Listener listener);

    /** The listener gets nothing more. */
    void unsubscribe(Listener listener);

    /** Asks for the next older headlines of a symbol that someone follows. They come like all others, if there are any. */
    default void more(String symbol) {
    }

    /** A stand-in for feeds without news. */
    static NewsFeed none(String why) {
        return new NewsFeed() {
            @Override
            public void subscribe(String symbol, Listener listener) {
                listener.onState(new FeedEvent.State(FeedEvent.Status.FAILED, why, Instant.now()));
            }

            @Override
            public void unsubscribe(Listener listener) {
            }
        };
    }
}
