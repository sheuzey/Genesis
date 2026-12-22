package com.heuzey.genesis.tape;

import java.math.BigDecimal;
import java.time.Instant;

/** One line of the tape: a trade, or a break in the data. Only {@link TapeModel} changes it. */
public final class TapeRow {

    public enum Side {
        /** At or above the ask. */
        BUY,
        /** At or below the bid. */
        SELL,
        NEUTRAL
    }

    final BigDecimal bid;
    final BigDecimal ask;
    private final Instant time;
    /** When it reached this Mac, which decides when it is forgotten. */
    final Instant received;
    private final Instant gapEnd;
    private final String exchange;
    /** The exchange's id for this trade. A correction changes it. */
    long id;
    BigDecimal price;
    BigDecimal size;
    Side side;
    boolean extended;
    boolean corrected;
    boolean cancelled;

    TapeRow(Instant time, Instant received, String exchange, long id, BigDecimal price, BigDecimal size,
            BigDecimal bid, BigDecimal ask) {
        this.time = time;
        this.received = received;
        this.id = id;
        this.gapEnd = null;
        this.exchange = exchange;
        this.price = price;
        this.size = size;
        this.bid = bid;
        this.ask = ask;
    }

    /** A stretch where trades may be missing. */
    TapeRow(Instant from, Instant to) {
        this.time = from;
        this.received = to;
        this.gapEnd = to;
        this.exchange = "";
        this.bid = null;
        this.ask = null;
        this.side = Side.NEUTRAL;
    }

    public boolean isGap() {
        return gapEnd != null;
    }

    public Instant time() {
        return time;
    }

    public Instant gapEnd() {
        return gapEnd;
    }

    public String exchange() {
        return exchange;
    }

    public BigDecimal price() {
        return price;
    }

    public BigDecimal size() {
        return size;
    }

    public Side side() {
        return side;
    }

    public boolean extended() {
        return extended;
    }

    public boolean corrected() {
        return corrected;
    }

    public boolean cancelled() {
        return cancelled;
    }
}
