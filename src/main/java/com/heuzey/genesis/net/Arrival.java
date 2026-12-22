package com.heuzey.genesis.net;

import java.time.Instant;

/** When a message arrived: nanos for measuring gaps, wall for comparing with the sender's clock. */
public record Arrival(long nanos, Instant wall) {

    public static Arrival now() {
        return new Arrival(System.nanoTime(), Instant.now());
    }
}
