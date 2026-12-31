package com.heuzey.genesis.ui;

import com.heuzey.genesis.testing.Fx;
import javafx.event.Event;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** The page of a chart, with 200 made-up candles. */
class ChartPageTest {

    /** In whole pixels, because the library can move it to the middle of its candle. */
    private static final String WHERE = "[cross.x, cross.y, cross.pane].map(Math.round).join(' ')";

    private Stage stage;
    private WebView web;
    private WebEngine engine;

    @BeforeAll
    static void startJavaFx() {
        Fx.start();
    }

    private Object ask(String script) {
        Object[] answer = new Object[1];
        assertDoesNotThrow(() -> Fx.run(() -> answer[0] = engine.executeScript(script)));
        return answer[0];
    }

    /** The page takes no mouse before it is laid out, so this can need more than one try. */
    private void moveUntil(String expected, double x) throws Exception {
        until(expected, () -> {
            move(x);
            return (boolean) ask(expected);
        });
    }

    private void move(double x) {
        assertDoesNotThrow(() -> Fx.run(() -> {
            Point2D at = web.localToScreen(x, 150);
            Event.fireEvent(web, new MouseEvent(MouseEvent.MOUSE_MOVED, x, 150, at.getX(), at.getY(), MouseButton.NONE, 0,
                    false, false, false, false, false, false, false, false, false, true, null));
        }));
    }

    @Test
    void theCrosshairIsGoneOnlyWhileTheNewestCandlesChange() throws Exception {
        Fx.run(() -> {
            web = new WebView();
            engine = web.getEngine();
            stage = new Stage();
            stage.setScene(new Scene(web, 700, 500));
            stage.show();
            engine.loadContent(ChartPane.PAGE);
        });
        until("the page", () -> "function".equals(ask("typeof update")));
        ask("""
                const candle = (i, close) => [1000000 + 60 * i, 100, 102, 98, close, 1000, 0, 1];
                setup([{kind: 'VOLUME', name: 'Volume', color: '#888', column: 8}], {volume: 0.2, macd: 0.2});
                show([...Array(200).keys()].map(i => candle(i, 101)), true, 2, true, 0, 0);""");
        until("the view", () -> (boolean) ask("chart.timeScale().getVisibleLogicalRange() !== null && candles.priceToCoordinate(100) !== null"));
        ask("""
                let gone = 0, put = null;
                const clear = chart.clearCrosshairPosition.bind(chart), set = chart.setCrosshairPosition.bind(chart);
                chart.clearCrosshairPosition = () => {
                    gone++;
                    clear();
                };
                chart.setCrosshairPosition = (price, time, series) => {
                    put = time;
                    set(price, time, series);
                };""");
        moveUntil("pointed !== null", 300);
        Object under = ask("pointed");
        Object where = ask(WHERE);
        for (int i = 1; i <= 2; i++) {
            ask("put = null; update([candle(199, 99.5)])");
            assertEquals(i, ask("gone"));
            assertEquals(ask("rows[pointed][TIME]"), ask("put"));
            assertEquals(under, ask("pointed"), "the numbers at the top left are still of the candle under the mouse");
            assertEquals(where, ask(WHERE));
        }
        assertEquals(99.5, ((Number) ask("rows[199][CLOSE]")).doubleValue());
        // All new rows, and then again only the newest.
        ask("show([...Array(200).keys()].map(i => candle(i, 101)), true, 2, false, 0, 0)");
        assertEquals(where, ask(WHERE));
        ask("put = null; update([candle(199, 99.6)])");
        assertEquals(4, ask("gone"));
        assertEquals(ask("rows[pointed][TIME]"), ask("put"));
        // Beside the candles there is no time to put it back to, so it stays.
        moveUntil("pointed === null && cross !== null", ((Number) ask("chart.timeScale().logicalToCoordinate(199)")).doubleValue() + 14);
        ask("update([candle(199, 99.7)])");
        assertEquals(4, ask("gone"));
        assertEquals(false, ask("lifted"));
        Fx.run(stage::close);
    }
}
