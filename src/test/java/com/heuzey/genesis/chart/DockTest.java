package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Dock.Leaf;
import com.heuzey.genesis.chart.Dock.Side;
import com.heuzey.genesis.chart.Dock.Split;
import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class DockTest {

    /** Side by side is [A 50 | B 50] and on top of each other is (A 50 / B 50). */
    private static String text(Dock<String> dock) {
        return switch (dock) {
            case Leaf<String> leaf -> leaf.item();
            case Split<String> s -> s.parts().stream().map(p -> text(p.dock()) + " " + Math.round(p.share() * 100))
                    .collect(Collectors.joining(s.stacked() ? " / " : " | ", s.stacked() ? "(" : "[", s.stacked() ? ")" : "]"));
        };
    }

    private final Dock<String> a = new Leaf<>("A");

    @Test
    void aViewCanGoToEverySideOfAnother() {
        assertEquals("[B 50 | A 50]", text(a.with("B", "A", Side.LEFT)));
        assertEquals("[A 50 | B 50]", text(a.with("B", "A", Side.RIGHT)));
        assertEquals("(B 50 / A 50)", text(a.with("B", "A", Side.TOP)));
        assertEquals("(A 50 / B 50)", text(a.with("B", "A", Side.BOTTOM)));
    }

    @Test
    void itTakesHalfOfThatPlaceAndLeavesTheOthersAlone() {
        Dock<String> two = a.with("B", "A", Side.RIGHT);
        assertEquals("[A 25 | C 25 | B 50]", text(two.with("C", "A", Side.RIGHT)));
        assertEquals("[A 50 | (B 50 / C 50) 50]", text(two.with("C", "B", Side.BOTTOM)));
    }

    @Test
    void aWholeEdgeGoesAlongEverything() {
        Dock<String> two = a.with("B", "A", Side.RIGHT);
        assertEquals("([A 50 | B 50] 67 / C 33)", text(two.with("C", Side.BOTTOM)));
        assertEquals("[C 33 | A 33 | B 33]", text(two.with("C", Side.LEFT)));
    }

    @Test
    void theOthersFillThePlaceOfAViewThatLeaves() {
        Dock<String> three = a.with("B", "A", Side.RIGHT).with("C", "B", Side.BOTTOM);
        assertEquals("[A 50 | C 50]", text(three.without("B")));
        assertEquals("(B 50 / C 50)", text(three.without("A")));
        assertNull(a.without("A"));
        // What is left inside a split that goes the same way joins it.
        Dock<String> four = a.with("B", "A", Side.RIGHT).with("C", "B", Side.BOTTOM).with("D", "C", Side.RIGHT);
        assertEquals("[A 50 | C 25 | D 25]", text(four.without("B")));
    }

    @Test
    void twoViewsCanChangePlaces() {
        Dock<String> three = a.with("B", "A", Side.RIGHT).with("C", "B", Side.BOTTOM);
        assertEquals("[C 50 | (B 50 / A 50) 50]", text(three.swap("A", "C")));
    }
}
