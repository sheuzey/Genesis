package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;

/** Anything a trade feed can report, in the order it happened. */
public sealed interface FeedEvent {

    /**
     * @param setsLast false for odd lots, late reports and others that do not count as the stock's last price
     * @param atMarket whether these shares changed hands at this price at this time. True for odd lots, and false for reports
     *                 at an average price, late ones, and the exchanges' summaries of an auction
     */
    record Trade(String symbol, long id, String exchange, BigDecimal price, BigDecimal size,
                 Instant time, Arrival arrival, boolean setsLast, boolean atMarket) implements FeedEvent {

        public Trade(String symbol, long id, String exchange, BigDecimal price, BigDecimal size, Instant time, Arrival arrival, boolean setsLast) {
            this(symbol, id, exchange, price, size, time, arrival, setsLast, setsLast);
        }

        public Trade(String symbol, long id, String exchange, BigDecimal price, BigDecimal size, Instant time, Arrival arrival) {
            this(symbol, id, exchange, price, size, time, arrival, true);
        }
    }

    /**
     * The best bid and ask on the same feed as the trades. A side with no quote is null.
     *
     * @param bidSize shares at the one exchange that has the best bid
     * @param time    when the exchange sent it, or null while unknown
     */
    record Quote(String symbol, BigDecimal bid, BigDecimal ask, long bidSize, long askSize, Instant time, Arrival arrival) implements FeedEvent {

        /** Only the prices, which is enough to color trades. */
        public Quote(String symbol, BigDecimal bid, BigDecimal ask) {
            this(symbol, bid, ask, 0, 0, null, null);
        }
    }

    /** Replaces an earlier trade. The corrected trade has a new id. */
    record Correction(String symbol, String exchange, long originalId, long newId,
                      BigDecimal price, BigDecimal size) implements FeedEvent {
    }

    record Cancel(String symbol, String exchange, long id) implements FeedEvent {
    }

    /** Everything that is known about a halt, or that it is over. Each replaces the one before it. */
    record HaltChange(String symbol, Halt halt) implements FeedEvent {
    }

    /** The stock can only trade between these prices from now on, in {@link Px} units. Both are 0 when there are none any more. */
    record Limits(String symbol, long up, long down, Instant time) implements FeedEvent {
    }

    record State(Status status, String detail, Instant at) implements FeedEvent {
        /** As of now. */
        public State(Status status, String detail) {
            this(status, detail, Instant.now());
        }
    }

    enum Status {
        CONNECTING,
        LIVE,
        /** Lost, and trying again by itself. */
        RECONNECTING,
        /** Will not work until something is fixed, such as a wrong key. */
        FAILED
    }
}
