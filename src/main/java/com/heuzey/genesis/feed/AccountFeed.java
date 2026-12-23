package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Position and working orders for one symbol, wherever the orders were placed. Read-only. */
public interface AccountFeed extends AutoCloseable {

    enum Side {
        BUY, SELL
    }

    /**
     * @param instruction Schwab's own word: BUY, SELL, SELL_SHORT or BUY_TO_COVER
     * @param type        short order type for display, such as LMT or STP. Anything Genesis could not send itself says more,
     *                    such as LMT GTC, and must not be replaced, because that would lose it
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

    /**
     * What an order has filled so far.
     *
     * @param instruction as in {@link Order}
     * @param ordered     the size of the whole order
     * @param price       the average, or null if the broker gave none
     */
    record Fill(String symbol, String instruction, BigDecimal shares, BigDecimal ordered, BigDecimal price) {
    }

    /**
     * @param orders  the open orders for this symbol
     * @param listed  the ID of every order in the list, finished ones too. A broker can take a moment to list a new order.
     * @param refused orders the broker turned down after first accepting them, with its reason
     * @param fills   every order in the list that filled at least in part, in any symbol
     * @param asOf    {@link System#nanoTime} from just before reading began
     */
    record Snapshot(String symbol, Position position, List<Order> orders, Set<String> listed, Map<String, String> refused,
                    Map<String, Fill> fills, long asOf) {
    }

    interface Listener {
        void onSnapshot(Snapshot snapshot);

        /** The position and orders are not known now. Earlier ones must not be trusted. */
        void onUnknown(String reason);
    }

    /** Each listener follows one symbol. */
    void follow(String symbol, Listener listener);

    void unfollow(Listener listener);

    /** Reads now, and blocks until done. Orders are read before the position. */
    Snapshot read(String symbol) throws Exception;

    /** Reads for every listener again soon. Does not block for long. */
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
            public void unfollow(Listener listener) {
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
