package com.heuzey.genesis.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ColumnWidthsTest {

    private final ColumnWidths c = new ColumnWidths(new double[]{150, 120, 120}, new double[]{118, 70, 70});

    @Test
    void findsTheDividerUnderThePointer() {
        assertEquals(0, c.dividerAt(147));
        assertEquals(1, c.dividerAt(275));
        assertEquals(-1, c.dividerAt(200));
    }

    @Test
    void draggingMovesLaterColumnsAlong() {
        c.drag(0, 200, 640);
        assertEquals(200, c.right(0));
        assertEquals(320, c.right(1));
        assertEquals(440, c.right(2));
        c.reset(0);
        assertEquals(390, c.right(2));
    }

    @Test
    void columnsStayReadableAndDividersStayReachable() {
        c.drag(1, 0, 640);
        assertEquals(70, c.right(1) - c.left(1));
        c.drag(1, 5000, 640);
        assertEquals(635, c.right(2));
        // Even in a view that is already too narrow.
        c.drag(1, 5000, 200);
        assertEquals(70, c.right(1) - c.left(1));
    }
}
