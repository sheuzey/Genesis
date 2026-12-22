package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.util.List;

/** Receives market state on a feed thread. Each message replaces the one before it. */
public interface DepthListener {

    /** Shares offered at one price. Prices are in {@link Px} units. */
    record Level(long price, long size) {
    }

    /** A full snapshot of one book. Several books can cover the same symbol. */
    record Book(String source, String symbol, List<Level> bids, List<Level> asks, Arrival arrival) {
    }

    /** Best bid, best ask and last trade. Prices are in {@link Px} units, and 0 means unknown. */
    record Top(String symbol, long bid, long ask, long last, long volume, Arrival arrival) {
    }

    void onBook(Book book);

    void onTop(Top top);

    void onState(FeedEvent.State state);
}
