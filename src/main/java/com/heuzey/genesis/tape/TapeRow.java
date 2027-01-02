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

    /** The best quote that it met, or null while unknown. */
    BigDecimal bid;
    BigDecimal ask;
    final long time;
    /** The newest time of this row and those before it, back to a gap. */
    final long newest;
    /** When it reached this Mac, which decides when it is forgotten. For a gap, when it ended. */
    private final long received;
    private final boolean gap;
    /** As in {@link com.heuzey.genesis.feed.FeedEvent.Trade}. */
    final boolean atMarket;
    final String exchange;
    /** The exchange's id for this trade. A correction changes it. */
    long id;
    BigDecimal price;
    BigDecimal size;
    Side side;
    boolean cancelled;

    TapeRow(Instant time, Instant received, String exchange, long id, BigDecimal price, BigDecimal size, boolean atMarket,
            TapeRow before) {
        this.time = nanos(time);
        this.newest = before == null || before.gap ? this.time : Math.max(before.newest, this.time);
        this.received = nanos(received);
        this.id = id;
        this.gap = false;
        this.atMarket = atMarket;
        this.exchange = exchange;
        this.price = price;
        this.size = size;
    }

    /** A stretch where trades may be missing. */
    TapeRow(Instant from, Instant to) {
        this.time = nanos(from);
        this.newest = this.time;
        this.received = nanos(to);
        this.gap = true;
        this.atMarket = false;
        this.exchange = "";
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

    long received() {
        return received;
    }

    /** Colors it by the quote that it met. */
    void met(PastQuotes.Quote quote) {
        bid = quote.bid();
        ask = quote.ask();
        color();
    }

    void color() {
        side = ask != null && price.compareTo(ask) >= 0 ? Side.BUY : bid != null && price.compareTo(bid) <= 0 ? Side.SELL : Side.NEUTRAL;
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

    public boolean cancelled() {
        return cancelled;
    }
}
