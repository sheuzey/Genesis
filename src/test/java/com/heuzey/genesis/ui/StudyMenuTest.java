package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.testing.Fx;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class StudyMenuTest {

    private final List<Integer> widths = new ArrayList<>();
    private final List<List<Study>> studies = new ArrayList<>();
    private StudyMenu menu;
    @TempDir
    private Path folder;
    private Drawings drawings;
    private List<Node> vwap;

    @BeforeAll
    static void start() {
        Fx.start();
    }

    private void open(int width) {
        drawings = new Drawings(folder.resolve("drawings.json"), "test");
        menu = new StudyMenu(ChartSetup.DEFAULT.withVwapWidth(width), drawings, () -> "AAPL", studies::add, widths::add);
        menu.getOnShowing().handle(null);
        vwap = menu.getItems().stream().filter(CustomMenuItem.class::isInstance).map(i -> all(((CustomMenuItem) i).getContent()).toList())
                .filter(row -> row.stream().anyMatch(n -> n instanceof CheckBox c && c.getText().equals("VWAP"))).findFirst().orElseThrow();
    }

    private static Stream<Node> all(Node n) {
        return Stream.concat(Stream.of(n), n instanceof Parent p ? p.getChildrenUnmodifiable().stream().flatMap(StudyMenuTest::all) : Stream.empty());
    }

    private <T> T find(Class<T> kind, int at) {
        return vwap.stream().filter(kind::isInstance).map(kind::cast).skip(at).findFirst().orElseThrow();
    }

    @Test
    void theButtonsBesideTheVwapChangeItsThickness() throws Exception {
        Fx.run(() -> {
            open(ChartSetup.VWAP_WIDTH);
            assertEquals("3", find(TextField.class, 0).getText());
            assertEquals(List.of(), widths, "opening it changes nothing");
            find(Button.class, 0).fire();
            find(Button.class, 1).fire();
            find(Button.class, 1).fire();
            find(Button.class, 1).fire();
            assertTrue(find(Button.class, 1).isDisabled(), "a line cannot be thinner than one pixel");
            assertEquals(List.of(4, 3, 2, 1), widths);
            assertEquals(List.of(), studies);
        });
    }

    @Test
    void anEmptyBoxOrAZeroLeavesTheLineAsItIs() throws Exception {
        Fx.run(() -> {
            open(5);
            find(TextField.class, 0).setText("");
            find(TextField.class, 0).setText("0");
            assertEquals(List.of(), widths);
            menu.getOnShowing().handle(null);
            assertEquals("5", find(TextField.class, 0).getText());
            find(TextField.class, 0).setText("9");
            assertEquals(List.of(9), widths);
            assertTrue(find(Button.class, 0).isDisabled());
        });
    }

    @Test
    void switchingTheVwapOffDoesNotForgetItsThickness() {
        ChartSetup thick = ChartSetup.DEFAULT.withVwapWidth(6);
        assertEquals(6, thick.with(List.of(Study.MACD)).with(Study.DEFAULT).vwapWidth());
        assertEquals(6, thick.with(Timeframe.DAY).vwapWidth());
    }

    @Test
    void theKeyLevelsAreSwitchedForAllChartsAtOnce() throws Exception {
        Fx.run(() -> {
            open(2);
            CheckBox box = box("Key levels");
            assertTrue(box.isSelected());
            box.fire();
            assertFalse(drawings.showsKeyLevels());
            assertFalse(new Drawings(folder.resolve("drawings.json"), "replay").showsKeyLevels(), "also at the next launch");
            drawings.showKeyLevels(true);
            menu.getOnShowing().handle(null);
            assertTrue(box.isSelected(), "another chart switched it");
        });
    }

    @Test
    void theTradesOfTheUserCanBeSwitchedOff() throws Exception {
        Fx.run(() -> {
            open(2);
            CheckBox box = box("Your trades");
            assertTrue(box.isSelected());
            box.fire();
            assertFalse(drawings.showsTrades());
            assertTrue(drawings.showsKeyLevels());
            assertFalse(new Drawings(folder.resolve("drawings.json"), "replay").showsTrades(), "also at the next launch");
            drawings.showTrades(true);
            menu.getOnShowing().handle(null);
            assertTrue(box.isSelected(), "another chart switched it");
        });
    }

    @Test
    void thePivotLevelsAreOnAtFirstAndEachChartSwitchesItsOwn() throws Exception {
        Fx.run(() -> {
            open(2);
            CheckBox box = box("Pivot levels");
            assertTrue(box.isSelected());
            box.fire();
            assertFalse(studies.getLast().contains(Study.PIVOTS));
            box.fire();
            assertEquals(List.of(Study.DEFAULT), studies.subList(1, 2).stream().map(List::copyOf).toList());
            assertEquals(0, drawings.version());
        });
    }

    @Test
    void removedPivotLevelsCanBeBroughtBack() throws Exception {
        Fx.run(() -> {
            open(2);
            menu.getOnShowing().handle(null);
            Button again = menu.getItems().stream().filter(CustomMenuItem.class::isInstance).flatMap(i -> all(((CustomMenuItem) i).getContent()))
                    .filter(n -> n instanceof Button b && b.getText().startsWith("Bring back")).map(Button.class::cast).findFirst().orElseThrow();
            assertFalse(again.isVisible(), "none was removed");
            drawings.remove("AAPL", List.of(), List.of(1_200_300L, 1_400_300L));
            menu.getOnShowing().handle(null);
            assertEquals("Bring back 2", again.getText());
            again.fire();
            assertFalse(again.isVisible());
            assertTrue(drawings.hiddenPivots("AAPL").isEmpty());
        });
    }

    private CheckBox box(String name) {
        return menu.getItems().stream().filter(CustomMenuItem.class::isInstance).flatMap(i -> all(((CustomMenuItem) i).getContent()))
                .filter(n -> n instanceof CheckBox c && c.getText().equals(name)).map(CheckBox.class::cast).findFirst().orElseThrow();
    }
}
