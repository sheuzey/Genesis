package com.heuzey.genesis.feed;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The position and orders of an account, wherever the orders were placed. Read-only. */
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
     * @param shares negative when short, zero when flat
     */
    record Position(BigDecimal shares, BigDecimal averagePrice) {
        public static final Position FLAT = new Position(BigDecimal.ZERO, BigDecimal.ZERO);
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

    /**
     * What the broker's stream says about an order. It comes sooner than the list, which is still what counts.
     *
     * @param what the broker's own word for it, such as OrderFillCompleted
     * @param fill what the order has filled so far, or null if this does not say
     */
    record Activity(String what, String orderId, Fill fill) {
    }

    interface Listener {
        void onSnapshot(Snapshot snapshot);

        /** The fills of a snapshot that is on its way, because the position takes longer to read. */
        default void onFills(Map<String, Fill> fills) {
        }

        default void onActivity(Activity activity) {
        }

        /** The position and orders are not known now. Earlier ones must not be trusted. */
        void onUnknown(String reason);
    }

    interface DayListener {
        void onDay(AccountDay day);

        /** The account cannot be read now. */
        void onUnknown(String reason);
    }

    /** Each listener follows one symbol. */
    void follow(String symbol, Listener listener);

    void unfollow(Listener listener);

    /** Follows the whole account. */
    void followDay(DayListener listener);

    void unfollowDay(DayListener listener);

    /** Reads now, and blocks until done. Orders are read before the position. */
    Snapshot read(String symbol) throws Exception;

    /**
     * What the broker booked on these days and between them. Asks for it now, and blocks until done, which can take many
     * seconds for many days.
     */
    default BookedTrades booked(LocalDate first, LocalDate last) throws IOException, InterruptedException {
        throw new IOException("This account has no list of its trades");
    }

    /** Reads for every listener again soon. Does not block for long. */
    void refresh();

    @Override
    void close();
}
