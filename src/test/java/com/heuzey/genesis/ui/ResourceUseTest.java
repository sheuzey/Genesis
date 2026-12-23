package com.heuzey.genesis.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResourceUseTest {

    @Test
    void measuresThisProcess() {
        ResourceUse use = new ResourceUse();
        long start = System.nanoTime();
        use.read(start);
        assertEquals("–", use.cpu());
        // Keep one core busy for a moment.
        while (System.nanoTime() - start < 200_000_000L) {
            Thread.onSpinWait();
        }
        use.read(System.nanoTime());
        double cpu = Double.parseDouble(use.cpu().replace("%", ""));
        assertTrue(cpu > 30 && cpu <= 100.0 * Runtime.getRuntime().availableProcessors(), use.cpu());
        long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        assertTrue(use.footprint() > used, use.footprint() + " is less than the " + used + " Java uses");
    }

    @Test
    void largeAmountsAreInGigabytes() {
        assertEquals("412 MB", ResourceUse.bytes(412L << 20));
        assertEquals("1.25 GB", ResourceUse.bytes(1280L << 20));
    }
}
