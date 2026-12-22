package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.util.List;

/** Position and working orders for one symbol, wherever the orders were placed. Read-only. */
public interface AccountFeed extends AutoCloseable {

    enum Side {
        BUY, SELL
    }

    /**
     * @param instruction Schwab's own word: BUY, SELL, SELL_SHORT or BUY_TO_COVER
     * @param type        short order type for display, such as LMT or STP
     * @param price       where it sits on the ladder in {@link Px} units, or 0 if it has no price
     * @param waiting     true if it is held until another order or condition happens
     */
    record Order(String id, Side side, String instruction, String type, long price, BigDecimal remaining,
                 boolean extended, boolean waiting) {
    }

    /**
     * @param shares  negative when short, zero when flat
     * @param dayGain today's profit or loss as Schwab reports it, or null if it gave none
     */
    record Position(BigDecimal shares, BigDecimal averagePrice, BigDecimal dayGain) {
        public static final Position FLAT = new Position(BigDecimal.ZERO, BigDecimal.ZERO, null);
    }

    /** @param asOf {@link System#nanoTime} from just before reading began */
    record Snapshot(String symbol, Position position, List<Order> orders, long asOf) {
    }

    interface Listener {
        void onSnapshot(Snapshot snapshot);

        /** The position and orders are not known now. Earlier ones must not be trusted. */
        void onUnknown(String reason);
    }

    void follow(String symbol, Listener listener);

    /** Reads now, and blocks until done. Orders are read before the position. */
    Snapshot read(String symbol) throws Exception;

    /** Reads the followed symbol again soon. Does not block for long. */
    void refresh();

    @Override
    void close();

    static AccountFeed none(String why) {
        return new AccountFeed() {
            @Override
            public void follow(String symbol, Listener listener) {
                listener.onUnknown(why);
            }

            @Override
            public Snapshot read(String symbol) throws java.io.IOException {
                throw new java.io.IOException(why);
            }

            @Override
            public void refresh() {
            }

            @Override
            public void close() {
            }
        };
    }
}
