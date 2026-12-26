package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.Set;

/** A source of news by stock. No call blocks. */
public interface NewsFeed {

    /** Called on a feed thread. */
    interface Listener {
        /** The recent ones come first, in any order, and then each new one. The same one can come again. */
        void onHeadline(Headline headline);

        void onState(FeedEvent.State state);

        /**
         * From this time on, everything that a source has of these kinds has come. Older ones follow after {@link #more}.
         *
         * @param since {@link Instant#MIN} if nothing older is left
         */
        default void onReach(Set<Headline.Kind> kinds, Instant since) {
        }
    }

    /** Several listeners can follow the same symbol. Each first gets what is already known. */
    void subscribe(String symbol, Listener listener);

    /** The listener gets nothing more. */
    void unsubscribe(Listener listener);

    /** Asks for the next older headlines of a symbol that someone follows, from the sources that bring one of these kinds. */
    default void more(String symbol, Set<Headline.Kind> kinds) {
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
