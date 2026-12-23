package com.heuzey.genesis.tape;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One line of the tape: a trade, or a break in the data. Only {@link TapeModel} changes it.
 * There can be hundreds of thousands, so times are plain nanoseconds instead of objects.
 */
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
    private final long time;
    /** When it reached this Mac, which decides when it is forgotten. For a gap, when it ended. */
    private final long received;
    private final boolean gap;
    final String exchange;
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
        this.time = nanos(time);
        this.received = nanos(received);
        this.id = id;
        this.gap = false;
        this.exchange = exchange;
        this.price = price;
        this.size = size;
        this.bid = bid;
        this.ask = ask;
    }

    /** A stretch where trades may be missing. */
    TapeRow(Instant from, Instant to) {
        this.time = nanos(from);
        this.received = nanos(to);
        this.gap = true;
        this.exchange = "";
        this.bid = null;
        this.ask = null;
        this.side = Side.NEUTRAL;
    }

    static long nanos(Instant t) {
        return Math.addExact(Math.multiplyExact(t.getEpochSecond(), 1_000_000_000L), t.getNano());
    }

    private static Instant instant(long nanos) {
        return Instant.ofEpochSecond(0, nanos);
    }

    boolean receivedBefore(long nanos) {
        return received < nanos;
    }

    public boolean isGap() {
        return gap;
    }

    public Instant time() {
        return instant(time);
    }

    /** When a gap ended. */
    public Instant gapEnd() {
        return instant(received);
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
