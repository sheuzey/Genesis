package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.stream.LongStream;

/**
 * Where the best bid, or the best ask, went during the last seconds. The broker's books are older than that. Once the market
 * has left a price, the shares that a book has there are gone, also if the market comes back to it.
 */
final class PriceTrail {

    /**
     * How long a change counts, in nanoseconds. Schwab sends a book that changed within about a second, up to 0.4 seconds late.
     * If nothing new came for longer than this, the book is as it was, so it is right again.
     */
    static final long KEPT = 3_000_000_000L;

    /** @param nanos when it arrived */
    private record Step(long price, Instant time, long nanos) {
    }

    private final Deque<Step> steps = new ArrayDeque<>();
    /** 0 while unknown. */
    private long price;

    /**
     * @param time  when the exchange sent it
     * @param nanos when it arrived
     * @return whether the price changed
     */
    boolean add(long newPrice, Instant time, long nanos) {
        while (!steps.isEmpty() && nanos - steps.getFirst().nanos >= KEPT) {
            steps.removeFirst();
        }
        // The first one is not a change: nobody knows what was before it.
        boolean changed = price != 0 && newPrice != price;
        if (changed) {
            steps.addLast(new Step(newPrice, time, nanos));
        }
        price = newPrice;
        return changed;
    }

    void clear() {
        steps.clear();
        price = 0;
    }

    /** The prices that it changed to after a moment on the exchange's clock. None if it is still the same as then. */
    LongStream since(Instant moment, long now) {
        return steps.stream().filter(s -> now - s.nanos < KEPT && s.time.isAfter(moment)).mapToLong(Step::price);
    }
}
