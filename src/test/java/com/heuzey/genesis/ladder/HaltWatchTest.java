package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent.Limits;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class HaltWatchTest {

    private static final Limits LIMITS = new Limits("TEST", 55_000, 45_000, Instant.EPOCH);

    private final HaltWatch watch = new HaltWatch();

    private boolean look(long bid, long ask, long last) {
        return watch.look(new Top("TEST", bid, ask, last, 0, Arrival.now()), LIMITS);
    }

    @Test
    void soundsOnceWhenThePriceGetsClose() {
        assertFalse(look(49_900, 50_100, 50_000));
        assertFalse(look(54_300, 54_500, 54_400));
        assertTrue(look(54_400, 54_600, 54_500));
        assertTrue(watch.isNear());
        assertFalse(look(54_900, 55_000, 55_000));
        assertFalse(look(54_200, 54_400, 54_300));
        assertTrue(watch.isNear(), "it has to get away further before it counts again");
        assertFalse(look(53_000, 53_200, 53_100));
        assertFalse(watch.isNear());
        assertTrue(look(45_300, 45_500, 45_400));
    }

    @Test
    void aBidAtTheLimitIsEnough() {
        assertFalse(look(49_900, 50_100, 50_000));
        assertTrue(look(55_000, 0, 52_000));
        watch.reset();
        assertFalse(look(49_900, 50_100, 50_000));
        assertFalse(look(0, 0, 50_000), "no quote is not a price of 0");
        assertTrue(look(0, 45_000, 48_000));
    }

    @Test
    void aStockThatWasCloseWhenItWasLoadedMakesNoSound() {
        assertFalse(look(54_900, 55_000, 55_000));
        assertTrue(watch.isNear());
        assertFalse(watch.look(null, LIMITS));
        assertFalse(watch.look(new Top("TEST", 1, 2, 3, 0, Arrival.now()), null));
        assertFalse(watch.isNear());
    }
}
