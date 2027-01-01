package com.heuzey.genesis.ui;

import com.heuzey.genesis.ui.TableCanvas.Cell;
import com.heuzey.genesis.ui.TableCanvas.Cells;
import com.heuzey.genesis.ui.TableCanvas.Column;
import com.heuzey.genesis.ui.TableCanvas.Heading;
import com.heuzey.genesis.ui.TableCanvas.Row;
import com.heuzey.genesis.testing.Fx;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TableCanvasTest {

    private static final double ON_BUTTON = 360;

    private final List<String> cancelled = new ArrayList<>();
    private TableCanvas table;

    @BeforeAll
    static void toolkit() {
        Fx.start();
    }

    @BeforeEach
    void start() {
        table = new TableCanvas(List.of(new Column("A", false, 100, 50)), heading -> {
        }, cancelled::add);
        table.resize(400, 300);
        // The first rows count as moved too.
        show("1", "2", "3");
        waitToReact();
    }

    private static Row row(String id) {
        return new Cells(List.of(Cell.of("order " + id)), id.isEmpty() ? null : id);
    }

    private void show(String... ids) {
        List<Row> rows = new ArrayList<>(List.of(new Heading("k", "Active", true)));
        for (String id : ids) {
            rows.add(row(id));
        }
        table.show(rows, null, "");
    }

    private static void waitToReact() {
        try {
            Thread.sleep(550);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void mouse(EventType<MouseEvent> type, double x, int row) {
        double y = RowCanvas.HEADER + (row + 0.5) * RowCanvas.ROW;
        Event.fireEvent(table, new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, true, false, true, null));
    }

    private void click(double x, int row) {
        mouse(MouseEvent.MOUSE_PRESSED, x, row);
        mouse(MouseEvent.MOUSE_RELEASED, x, row);
    }

    @Test
    void aClickOnTheButtonOfARow() {
        click(ON_BUTTON, 2);
        assertEquals(List.of("2"), cancelled);
        click(200, 2);
        // Close to it is not on it.
        click(330, 2);
        click(396, 2);
        click(ON_BUTTON, 0);
        click(ON_BUTTON, 4);
        assertEquals(List.of("2"), cancelled);
    }

    @Test
    void movingAwayWithTheButtonDownCancelsNothing() {
        mouse(MouseEvent.MOUSE_PRESSED, ON_BUTTON, 2);
        mouse(MouseEvent.MOUSE_RELEASED, ON_BUTTON, 1);
        mouse(MouseEvent.MOUSE_PRESSED, ON_BUTTON, 2);
        mouse(MouseEvent.MOUSE_RELEASED, 200, 2);
        assertEquals(List.of(), cancelled);
    }

    @Test
    void aRowThatJustSlidUnderTheMouseIsNotTheOneThatWasMeant() {
        show("2", "3");
        click(ON_BUTTON, 1);
        assertEquals(List.of("1"), cancelled);
        waitToReact();
        click(ON_BUTTON, 1);
        assertEquals(List.of("1", "2"), cancelled);
        show("", "2", "3");
        click(ON_BUTTON, 1);
        assertEquals(List.of("1", "2", "2"), cancelled);
    }

    @Test
    void aRowThatOpensGetsItsOwnClicks() {
        List<String> opened = new ArrayList<>();
        table.onOpen(opened::add);
        table.show(List.of(stock("A", "1"), stock("B", "1")), null, "");
        waitToReact();
        click(200, 1);
        click(200, 2);
        assertEquals(List.of("B"), opened);
        mouse(MouseEvent.MOUSE_PRESSED, 200, 0);
        mouse(MouseEvent.MOUSE_RELEASED, 200, 1);
        assertEquals(List.of("B"), opened);
        table.show(List.of(stock("B", "2"), stock("A", "2")), null, "");
        // Another text in the same rows is not another move.
        table.show(List.of(stock("B", "3"), stock("A", "3")), null, "");
        click(200, 0);
        assertEquals(List.of("B", "A"), opened);
        assertEquals(List.of(), cancelled);
    }

    private static Row stock(String symbol, String price) {
        return new Cells(List.of(Cell.of(symbol + " " + price)), null, symbol);
    }

    @Test
    void rowsThatMoveWhileTheButtonIsDownChangeNothing() {
        mouse(MouseEvent.MOUSE_PRESSED, ON_BUTTON, 1);
        show("2", "3");
        mouse(MouseEvent.MOUSE_RELEASED, ON_BUTTON, 1);
        assertEquals(List.of("1"), cancelled);
    }
}
