package com.heuzey.genesis.ui;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ColumnWidthsTest {

    private final ColumnWidths c = new ColumnWidths(new double[]{150, 120, 120}, new double[]{118, 70, 70});

    @BeforeEach
    void start() {
        c.fit(390);
    }

    private double width(int column) {
        return c.right(column) - c.left(column);
    }

    @Test
    void columnsAlwaysFillTheViewAndKeepTheirProportions() {
        assertEquals(150, c.right(0), 0.01);
        assertEquals(390, c.right(2), 0.01);
        c.fit(780);
        assertEquals(300, c.right(0), 0.01);
        assertEquals(780, c.right(2), 0.01);
    }

    @Test
    void inANarrowViewEveryColumnStaysReadable() {
        for (double view = 700; view >= c.minimum(); view -= 7) {
            c.fit(view);
            assertEquals(view, c.right(2), 0.01);
            assertTrue(width(0) >= 117.99 && width(1) >= 69.99 && width(2) >= 69.99, "at " + view);
        }
        c.fit(129);
        assertEquals(129, c.right(2), 0.01);
    }

    @Test
    void draggingMovesOnlyTheTwoColumnsBesideTheDivider() {
        c.drag(0, 200);
        assertEquals(200, c.right(0), 0.01);
        assertEquals(270, c.right(1), 0.01);
        c.drag(0, 5000);
        assertEquals(200, c.right(0), 0.01);
        c.drag(1, 0);
        assertEquals(270, c.right(1), 0.01);
        c.reset();
        assertEquals(150, c.right(0), 0.01);
    }

    @Test
    void theEdgeOfTheViewIsNotADivider() {
        assertEquals(0, c.dividerAt(147));
        assertEquals(1, c.dividerAt(272));
        assertEquals(-1, c.dividerAt(200));
        assertEquals(-1, c.dividerAt(389));
    }

    @Test
    void keptWidthsComeBack() {
        c.fit(600);
        c.drag(0, 300);
        List<Double> kept = c.shares();
        ColumnWidths later = new ColumnWidths(new double[]{150, 120, 120}, new double[]{118, 70, 70});
        later.use(kept);
        later.fit(600);
        assertEquals(300, later.right(0), 1e-9);
        for (List<Double> odd : List.of(List.<Double>of(), List.of(0.5, 0.5), List.of(0.5, 0.5, 0.0), List.of(0.5, 0.5, Double.NaN))) {
            later.use(odd);
            assertEquals(300, later.right(0), 1e-9);
        }
    }
}
