package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.testing.Fx;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TitleBarTest {

    @BeforeAll
    static void start() {
        Fx.start();
    }

    private static Stream<Node> all(Node n) {
        return Stream.concat(Stream.of(n), n instanceof Parent p ? p.getChildrenUnmodifiable().stream().flatMap(TitleBarTest::all) : Stream.empty());
    }

    /** The badges that show, in their order. */
    private static List<String> badges(boolean loaded, Shorting s) {
        TitleBar bar = new TitleBar(by -> {
        }, () -> {
        }, null);
        bar.shorting(loaded, s);
        return all(bar.view()).filter(n -> n instanceof Label && n.isVisible() && n.getStyle().contains("-fx-background-color")).map(n -> ((Label) n).getText()).toList();
    }

    @Test
    void saysWhetherTheStockCanBeBorrowed() throws Exception {
        Fx.run(() -> {
            assertEquals(List.of("EASY TO BORROW"), badges(true, new Shorting("X", Borrow.EASY, BigDecimal.ZERO, false)));
            assertEquals(List.of("HARD TO BORROW 12.5%"), badges(true, new Shorting("X", Borrow.HARD, new BigDecimal("12.5"), false)));
            assertEquals(List.of("HARD TO BORROW", "SSR"), badges(true, new Shorting("X", Borrow.HARD, null, true)));
            assertEquals(List.of("NOT AVAILABLE TO BORROW"), badges(true, new Shorting("X", Borrow.NONE, null, false)));
        });
    }

    @Test
    void doesNotGuessWhileNothingIsKnown() throws Exception {
        Fx.run(() -> {
            assertEquals(List.of(), badges(false, null));
            assertEquals(List.of("BORROW ?"), badges(true, null));
            assertEquals(List.of("BORROW ?"), badges(true, new Shorting("X", Borrow.UNKNOWN, null, null)));
        });
    }
}
