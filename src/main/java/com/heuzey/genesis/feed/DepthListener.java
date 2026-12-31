package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Receives market state on a feed thread. Except for the candles, each message replaces the one before it. */
public interface DepthListener {

    /** Shares of one exchange or market maker. */
    record Venue(String name, long size) {
    }

    /**
     * Shares offered at one price. Prices are in {@link Px} units.
     *
     * @param venues whose shares these are, as far as known
     */
    record Level(long price, long size, List<Venue> venues) {

        /** Without knowing whose they are. */
        public Level(long price, long size) {
            this(price, size, List.of());
        }
    }

    /**
     * A full snapshot of one book. Several books can cover the same symbol.
     *
     * @param time when the snapshot was taken, or null while unknown
     */
    record Book(String source, String symbol, List<Level> bids, List<Level> asks, Instant time, Arrival arrival) {

        /** Without the time of the snapshot. */
        public Book(String source, String symbol, List<Level> bids, List<Level> asks, Arrival arrival) {
            this(source, symbol, bids, asks, null, arrival);
        }
    }

    /**
     * Best bid, best ask and last trade. Prices are in {@link Px} units, and 0 means unknown.
     *
     * @param quoted when the exchange sent the bid and ask, or null while unknown
     * @param traded when the last trade took place, or null while unknown
     */
    record Top(String symbol, long bid, long ask, long last, long volume, Instant quoted, Instant traded, Arrival arrival) {

        /** Without the exchange's times. */
        public Top(String symbol, long bid, long ask, long last, long volume, Arrival arrival) {
            this(symbol, bid, ask, last, volume, null, null, arrival);
        }
    }

    enum Borrow {
        EASY, HARD, NONE, UNKNOWN
    }

    /**
     * Whether the stock can be shorted.
     *
     * @param rate       yearly borrowing cost in percent, or null
     * @param restricted true under the short sale restriction, or null while unknown
     */
    record Shorting(String symbol, Borrow borrow, BigDecimal rate, Boolean restricted) {
    }

    void onBook(Book book);

    void onTop(Top top);

    void onShorting(Shorting shorting);

    /** A one-minute candle, sent once that minute is over. */
    default void onMinute(Bar minute) {
    }

    /** Whether trading is halted. Not every broker says so. */
    default void onHalted(boolean halted) {
    }

    void onState(FeedEvent.State state);
}
