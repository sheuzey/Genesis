package com.heuzey.genesis.testing;

import com.heuzey.genesis.orders.OrderManager;

import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Waits for things that happen on other threads. */
public final class Wait {

    private static final Duration MOST = Duration.ofSeconds(10);

    private Wait() {
    }

    public static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + MOST.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "timed out waiting for " + what);
            Thread.sleep(2);
        }
    }

    public static void untilNotice(OrderManager orders, String text) throws InterruptedException {
        try {
            until("notice", () -> orders.notice().text().contains(text));
        } catch (AssertionError e) {
            fail("wanted the notice '" + text + "' but have '" + orders.notice().text() + "'");
        }
    }
}
