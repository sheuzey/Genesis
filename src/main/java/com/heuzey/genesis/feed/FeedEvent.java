package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;

/** Anything a trade feed can report, in the order it happened. */
public sealed interface FeedEvent {

    record Trade(String symbol, long id, String exchange, BigDecimal price, BigDecimal size,
                 Instant time, Arrival arrival) implements FeedEvent {
    }

    /** The best bid and ask on the same feed as the trades. A side with no quote is null. */
    record Quote(String symbol, BigDecimal bid, BigDecimal ask) implements FeedEvent {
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
