package com.heuzey.genesis.orders;

import java.util.ArrayDeque;

/** Keeps requests under Schwab's limit per minute, and holds some back for cancels and Flatten. */
final class RateLimiter {

    private static final long MINUTE = 60_000_000_000L;

    private final ArrayDeque<Long> sent = new ArrayDeque<>();
    private final int perMinute;
    private final int reserved;

    RateLimiter(int perMinute, int reserved) {
        this.perMinute = perMinute;
        this.reserved = reserved;
    }

    /** Takes one slot if there is one. Urgent requests may use the reserved slots. */
    synchronized boolean take(boolean urgent, long now) {
        while (!sent.isEmpty() && now - sent.peekFirst() >= MINUTE) {
            sent.removeFirst();
        }
        if (sent.size() >= (urgent ? perMinute : perMinute - reserved)) {
            return false;
        }
        sent.addLast(now);
        return true;
    }
}
