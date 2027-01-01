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
        ask("levels([98, 101], '#c9d147')");
        String shown = "foundTags.map(t => t.options().title + t.options().price + t.options().axisLabelVisible + t.options().lineVisible).join()";
        assertEquals("98truefalse,101truefalse", ask(shown));
        ask("setup(studies, heights); show(all(210), true, 2, true, 0, 0)");
        assertEquals("98truefalse,101truefalse", ask(shown), "other studies make a new chart");
        ask("shapes([{id: 1, price: 99}], '#bc8cff')");
        ask("levels([101], '#c9d147')");
        assertEquals("101truefalse", ask(shown));
        assertEquals(1, ask("tags.length"), "those of the user are not touched");
        ask("levels([], '#c9d147')");
        assertEquals(0, ask("foundTags.length"));
    }

    private static final String KEY = "edgeTags.map(t => t.options().title + ' ' + t.options().price).join('; ')";

    @Test
    void theHighAndTheLowAreThoseOfTheCandlesInView() throws Exception {
        open(200);
        // The price rises to 150 at candle 20 and falls to 50 at candle 100.
        ask("""
                const peaks = all(200);
                peaks[20][2] = 150;
                peaks[100][3] = 50;
                peaks[180][2] = 120;
                show(peaks.slice(), true, 2, true, 0, 0);
                levels([], '#c9d147', '#79c0ff', 0.01)""");
        until("both", () -> ask(KEY).equals("VIEW HIGH 150; VIEW LOW 50"));
        assertEquals(true, ask("edgeTags.every(t => t.options().lineVisible && t.options().axisLabelVisible)"));
        ask("chart.timeScale().setVisibleLogicalRange({from: 50, to: 150})");
        until("the peak is out of view", () -> ask(KEY).equals("VIEW HIGH 102; VIEW LOW 50"));
        ask("chart.timeScale().setVisibleLogicalRange({from: 150, to: 199})");
        until("the low is, too", () -> ask(KEY).equals("VIEW HIGH 120; VIEW LOW 98"));
        ask("update([[1000000 + 60 * 199, 100, 130, 98, 101, 1000, 0, 1]])");
        assertEquals("VIEW HIGH 130; VIEW LOW 98", ask(KEY), "the newest candle counts at once");
        ask("setup(studies, heights); show(peaks, true, 2, false, 0, 0)");
        until("a new chart keeps the view and has them", () -> ask(KEY).equals("VIEW HIGH 120; VIEW LOW 98"));
        ask("levels([], '#c9d147', null, 0.01)");
        assertEquals("", ask(KEY), "the key levels are off");
    }

    @Test
    void onePriceHasOneLineWithAllItsNames() throws Exception {
        open(200);
        String lines = "lines.map(l => l.options().title + ' ' + l.options().lineVisible + ' ' + l.options().axisLabelVisible).join('; ')";
        String found = "foundTags.map(t => t.options().price).join()";
        ask("levels([98.4, 100], '#c9d147', '#79c0ff', 0.01)");
        until("them", () -> ask(KEY).equals("VIEW HIGH 102; VIEW LOW 98"));
        assertEquals("100", ask(found), "the low in view has one line for its area");
        ask("mark([[102, '#79c0ff', 'DAY HIGH', true], [101, '#79c0ff', 'PREV CLOSE', true], [98, '#d29922', 'AVG 100']])");
        assertEquals("VIEW HIGH, DAY HIGH 102; VIEW LOW 98", ask(KEY));
        assertEquals("DAY HIGH false false; PREV CLOSE true true; AVG 100 true true", ask(lines), "an order or a position always has its own");
        ask("update([[1000000 + 60 * 199, 100, 103, 98, 101, 1000, 0, 1]])");
        assertEquals("VIEW HIGH 103; VIEW LOW 98", ask(KEY));
        assertEquals("DAY HIGH true true; PREV CLOSE true true; AVG 100 true true", ask(lines));
        // What the user can save is all there, also right next to them.
        ask("shapes([{id: -1, price: 98, offered: true}, {id: -2, price: 98.4, offered: true}], '#bc8cff')");
        assertEquals("98,98.4", ask("tags.map(t => t.options().price).join()"));
    }

    @Test
    void fromFarAwayOnlyTheStrongestOfSeveralLevelsHasALine() throws Exception {
        open(200);
        ask("levels([100, 100.05, 100.1, 101], '#c9d147')");
        String shown = "foundTags.map(t => t.options().price).join()";
        until("one for the three", () -> ask(shown).equals("100,101"));
        ask("candles.priceScale().setVisibleRange({from: 99.95, to: 100.2})");
        until("all three from close by", () -> ask(shown).equals("100,100.05,100.1,101"));
        ask("candles.priceScale().setVisibleRange({from: 50, to: 150})");
        until("one for all of them", () -> ask(shown).equals("100"));
    }

    @Test
    void anOfferedLevelHasAButtonToSaveItAndOthersDoNot() throws Exception {
        open(200);
        ask("shapes([{id: 1, price: 101}, {id: -1, price: 99, offered: true}], '#bc8cff')");
        String buttons = "BUTTONS.map(b => b.style.display).join()";
        ask("pointAt(drawn[0], {x: 200, y: 100})");
        assertEquals("block,none", ask(buttons));
        ask("pointAt(drawn[1], {x: 200, y: 100})");
        assertEquals("block,block", ask(buttons));
        // At the right edge they still fit beside each other.
        ask("pointAt(drawn[1], {x: chart.timeScale().width() - 12, y: 100})");
        assertEquals(true, ask("BUTTONS.every(b => parseFloat(b.style.left) + 16 <= chart.timeScale().width()) && BUTTONS[0].style.left !== BUTTONS[1].style.left"));
        ask("pointAt(null)");
        assertEquals("none,none", ask(buttons));
    }

    /** With more prices than the scale has room for, the library pushes the outermost out of sight. */
    @Test
    void otherLevelsMakeRoomForTheHighAndTheLow() throws Exception {
        open(200);
        ask("levels([], '#c9d147', '#79c0ff', 0)");
        ask("shapes([98.5, 99, 99.5, 100.5, 101, 101.5].map((price, i) => ({id: i + 1, price})), '#bc8cff')");
        String labeled = "tags.filter(t => t.options().axisLabelVisible).length";
        ask("chart.timeScale().applyOptions({rightOffset: 7})");
        until("room for all", () -> ask(labeled).equals(6));
        Fx.run(() -> stage.setHeight(200));
        until("fewer on a small chart", () -> (int) ask(labeled) < 6);
        assertEquals(6, ask("visible().length"), "they keep their lines");
        assertEquals(true, ask("edgeTags.every(t => t.options().axisLabelVisible)"));
        Fx.run(() -> stage.setHeight(500));
        until("room again", () -> ask(labeled).equals(6));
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

    /** Daily candles begin at midnight, and today's comes with the opening. */
    @Test
    void aFillBeforeTheOpeningIsNotOnTheDayBefore() throws Exception {
        open(200);
        ask("const daily = i => [i * 86400, 100, 102, 98, 101, 1000, 0, 1]");
        ask("const days = n => Array.from({length: n}, (x, i) => daily(100 + i))");
        ask("show(days(50), false, 2, true, 0, 0)");
        // At 8 AM after the last day, and at 5 PM on it.
        ask("fill([[150 * 86400 + 8 * 3600, 101, 100, true]])");
        assertEquals("", ask("[...filled.keys()].join()"));
        ask("fill([[149 * 86400 + 17 * 3600, 101, 100, true], [150 * 86400 + 8 * 3600, 101, 100, true]])");
        assertEquals("49", ask("[...filled.keys()].join()"));
        ask("update([daily(150)])");
        assertEquals("49,50", ask("[...filled.keys()].join()"), "today's candle is there");
        // A stock that began to trade yesterday.
        ask("show(days(1), false, 2, true, 0, 0)");
        ask("fill([[101 * 86400 + 8 * 3600, 101, 100, true]])");
        assertEquals("", ask("[...filled.keys()].join()"));
    }
}
