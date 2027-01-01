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
import org.junit.jupiter.api.AfterEach;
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

    /** A chart with this many candles, all in view. */
    private void open(int count) throws Exception {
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
                const all = count => [...Array(count).keys()].map(i => candle(i, 101));
                show(all(""" + count + "), true, 2, true, 0, 0);");
        until("the view", () -> (boolean) ask("chart.timeScale().getVisibleLogicalRange() !== null && candles.priceToCoordinate(100) !== null"));
    }

    @AfterEach
    void close() throws Exception {
        Fx.run(stage::close);
    }

    @Test
    void theCrosshairIsGoneOnlyWhileTheNewestCandlesChange() throws Exception {
        open(200);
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
        ask("show(all(200), true, 2, false, 0, 0)");
        assertEquals(where, ask(WHERE));
        ask("put = null; update([candle(199, 99.6)])");
        assertEquals(4, ask("gone"));
        assertEquals(ask("rows[pointed][TIME]"), ask("put"));
        // Beside the candles there is no time to put it back to, so it stays.
        moveUntil("pointed === null && cross !== null", ((Number) ask("chart.timeScale().logicalToCoordinate(199)")).doubleValue() + 14);
        ask("update([candle(199, 99.7)])");
        assertEquals(4, ask("gone"));
        assertEquals(false, ask("lifted"));
    }

    /** The row of the numbers at the top left, the one with the crosshair, and the one under the mouse. */
    private static final String ROWS = "[pointed, places.get(aimed), chart.timeScale().coordinateToLogical(300)].join(' ')";

    private void addUnderARestingMouse(int from, int count) throws Exception {
        // Where the library has the crosshair, which it does not tell: the last time that it was put somewhere or told about.
        ask("""
                let aimed = null;
                const set = chart.setCrosshairPosition.bind(chart);
                chart.setCrosshairPosition = (price, time, series) => {
                    aimed = time;
                    set(price, time, series);
                };
                chart.subscribeCrosshairMove(e => aimed = e.time ?? aimed);""");
        moveUntil("pointed !== null", 300);
        String mouse = (String) ask(WHERE);
        for (int i = from; i < from + count; i++) {
            ask("update([candle(" + i + ", 101)])");
            until("the crosshair to be on the candle under the mouse, and the numbers to be that one's: " + ask(ROWS) + " after row " + i,
                    () -> ((String) ask(ROWS)).matches("(\\d+) \\1 \\1"));
            assertEquals(mouse, ask(WHERE));
        }
        // The same with all rows anew.
        ask("show(all(" + (from + count + 1) + "), true, 2, false, 0, 0)");
        until("the crosshair to be right after new rows: " + ask(ROWS), () -> ((String) ask(ROWS)).matches("(\\d+) \\1 \\1"));
        assertEquals(mouse, ask(WHERE));
    }

    @Test
    void theNumbersFollowWhenCandlesMoveUnderTheMouse() throws Exception {
        open(70);
        ask("chart.timeScale().setVisibleLogicalRange({from: 30, to: 74})");
        until("the zoom", () -> (boolean) ask("chart.timeScale().getVisibleLogicalRange().from > 25"));
        addUnderARestingMouse(70, 5);
    }

    @Test
    void theCrosshairStaysWithTheMouseWhenCandlesGetNarrower() throws Exception {
        open(60);
        addUnderARestingMouse(60, 20);
    }

    @Test
    void theLevelsThatTheAppFoundStayOnTheScaleOfEveryNewChart() throws Exception {
        open(200);
        ask("levels([[1000600, 98, 'LOW'], [1003000, 101, '']], '#c9d147', false)");
        String shown = "foundTags.map(t => t.options().title + t.options().price + t.options().axisLabelVisible + t.options().lineVisible).join()";
        assertEquals("LOW98truefalse,101truefalse", ask(shown));
        assertEquals("10 50 0", ask("[later(1000600 - 1), later(1003000 - 1), later(0)].join(' ')"), "where their lines begin");
        ask("setup(studies, heights); show(all(210), true, 2, true, 0, 0)");
        assertEquals("LOW98truefalse,101truefalse", ask(shown), "other studies make a new chart");
        ask("shapes([{id: 1, price: 99}], '#bc8cff')");
        ask("levels([[1003000, 101, '']], '#bc8cff', true)");
        assertEquals("101truefalse", ask(shown));
        assertEquals(1, ask("tags.length"), "those of the user are not touched");
        ask("levels([], '#c9d147', false)");
        assertEquals(0, ask("foundTags.length"));
    }

    @Test
    void eachFillIsOnItsCandle() throws Exception {
        open(200);
        // The candles are a minute long. The second one is added to the first, the third is from before the chart, and the last from after it.
        ask("fill([[1000605, 101, 100, true], [1000650, 102, 300, true], [999000, 101, 5, true], [1000640, 103, 50, false], [1020000, 101, 7, true]])");
        assertEquals("10", ask("[...filled.keys()].join()"));
        assertEquals("400 101.75 50 103", ask("[filled.get(10).bought.shares, filled.get(10).bought.price, filled.get(10).sold.shares, filled.get(10).sold.price].join(' ')"));
        ask("show(all(210).slice(5), true, 2, false, 0, 0, true)");
        assertEquals("5", ask("[...filled.keys()].join()"), "the rows began later");
        ask("fill([[1000000 + 60 * 210 + 5, 101, 100, true]])");
        ask("update([candle(210, 101)])");
        assertEquals("205", ask("[...filled.keys()].join()"), "the candle came after the fill");
        assertEquals(true, ask("chart.timeScale().options().secondsVisible"));
    }
}
