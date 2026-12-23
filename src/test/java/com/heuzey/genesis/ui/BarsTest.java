package com.heuzey.genesis.ui;

import javafx.geometry.Insets;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BarsTest {

    private static Region box(double width) {
        Region r = new Region();
        r.setMinSize(width, 20);
        r.setPrefSize(width, 20);
        r.setMaxSize(Double.MAX_VALUE, 20);
        return r;
    }

    private static void size(Region bar, double width) {
        bar.resize(width, bar.prefHeight(width));
        bar.layout();
    }

    @Test
    void controlsMoveToMoreLinesAndNeverLeaveTheBar() {
        List<Region> boxes = List.of(box(80), box(60), box(70), box(90));
        FlowBar bar = new FlowBar(10, new Insets(5)).left(boxes.get(0), boxes.get(1)).right(boxes.get(2), boxes.get(3));
        size(bar, 500);
        assertEquals(30, bar.getHeight());
        assertEquals(495, boxes.get(3).getLayoutX() + boxes.get(3).getWidth(), 0.01);
        for (double w = 500; w >= bar.minWidth(-1); w -= 9) {
            size(bar, w);
            for (Region b : boxes) {
                assertTrue(b.getLayoutX() >= 5 && b.getLayoutX() + b.getWidth() <= w - 4.99, "at " + w);
                assertTrue(b.getLayoutY() + 20 <= bar.getHeight(), "at " + w);
            }
        }
        assertEquals(100, bar.minWidth(-1), 0.01);
        size(bar, 100);
        assertEquals(4 * 20 + 3 * 6 + 10, bar.getHeight(), 0.01);
    }

    @Test
    void messagesAreSplitBetweenWords() {
        assertEquals(List.of("one two", "three", "four"), WrappedText.split("one two three four", 8, String::length));
        assertEquals(List.of("toolongword"), WrappedText.split("toolongword", 3, String::length));
    }
}
