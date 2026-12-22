package com.heuzey.genesis.measure;

import com.heuzey.genesis.net.Arrival;

import java.time.Duration;
import java.time.Instant;

/** Rate, gaps and delay for one kind of update. */
final class FeedStats {

    final String name;
    final Distribution gapMicros = new Distribution();
    final Distribution delayMicros = new Distribution();
    /** The first message can be a snapshot of old data, so it does not count toward the rate or delay. */
    private final boolean firstIsSnapshot;
    private int updates;
    private long lastNanos;
    private boolean started;

    FeedStats(String name, boolean firstIsSnapshot) {
        this.name = name;
        this.firstIsSnapshot = firstIsSnapshot;
    }

    /** @param stamped the sender's own timestamp, or null if the message has none */
    void record(Arrival at, Instant stamped) {
        boolean first = !started;
        started = true;
        if (!first) {
            gapMicros.add((at.nanos() - lastNanos) / 1000);
        }
        lastNanos = at.nanos();
        if (first && firstIsSnapshot) {
            return;
        }
        updates++;
        if (stamped != null) {
            Duration d = Duration.between(stamped, at.wall());
            delayMicros.add(d.toSeconds() * 1_000_000 + d.toNanosPart() / 1000);
        }
    }

    int updates() {
        return updates;
    }
}
