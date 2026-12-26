package com.heuzey.genesis.chart;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SliceTest {

    @Test
    void aSliceLeavesRoomToGoOn() {
        Slice s = Slice.around(50_000, 200, 100_000);
        assertEquals(new Slice(49_450, 50_550), s);
        assertTrue(s.covers(50_000, 200, 100_000));
        assertTrue(s.covers(49_850, 200, 100_000), "a small step is no reason for a new one");
        assertFalse(s.covers(49_849, 200, 100_000));
        assertTrue(s.covers(50_150, 200, 100_000));
        assertFalse(s.covers(50_151, 200, 100_000));
        assertFalse(s.covers(50_000, 3_000, 100_000), "zoomed out");
        // A new one always has room.
        for (int count : new int[]{10, 600, 5_000}) {
            assertTrue(Slice.around(50_000, count, 100_000).covers(50_000, count, 100_000));
        }
    }

    @Test
    void itEndsWhereTheCandlesEnd() {
        assertEquals(new Slice(99_450, 100_000), Slice.around(100_000, 200, 100_000));
        assertTrue(new Slice(99_450, 100_000).covers(100_000, 200, 100_000));
        assertEquals(new Slice(0, 40), Slice.around(40, 200, 40));
        assertTrue(new Slice(0, 40).covers(3, 200, 40));
        assertEquals(new Slice(0, 0), Slice.around(0, 200, 0));
        assertTrue(Slice.isNearStart(1_599, 200));
        assertFalse(Slice.isNearStart(1_600, 200));
    }
}
