package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawing;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Pivots;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.StockDay;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.testing.Fx;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** A daily chart whose price goes from $100 up and down between $90 and $140, and the levels that Genesis finds in it. */
class ChartPaneTest {

    private static final long[] CORNERS = {1_000_000, 900_000, 1_200_000, 1_050_000, 1_400_000, 1_280_000};
    /** Where it turned, and where it began. */
    private static final List<Long> PRICES = List.of(899_700L, 1_000_300L, 1_049_700L, 1_200_300L, 1_400_300L);
    private static final String ALL = "89.97,100.03,104.97,120.03,140.03";
    private static final String BETWEEN = "100.03,104.97,120.03";

    @TempDir
    private Path folder;
    private Drawings drawings;
    private StockDay stock;
    private Candles candles;
    /** Candles of 5 minutes, of which there are none at first. */
    private List<Bar> minutes = List.of();
    private ChartPane pane;
    private Stage stage;

    private final PriceHistory history = new PriceHistory() {
        @Override
        public List<Bar> minutes(String symbol, int size, Instant from) {
            return minutes.stream().filter(b -> b.time() >= from.getEpochSecond()).toList();
        }

        @Override
        public Older older() {
            return (symbol, size, before) -> List.of();
        }

        @Override
        public List<Bar> days(String symbol) {
            List<Bar> bars = new ArrayList<>();
            LocalDate day = LocalDate.now(FeedInfo.MARKET);
            for (int i = 10 * (CORNERS.length - 1) - 1; i >= 0; i--) {
                day = day.minusDays(1);
                long from = CORNERS[i / 10];
                long step = (CORNERS[i / 10 + 1] - from) / 10;
                long open = from + i % 10 * step;
                long close = open + step;
                bars.add(Bar.of(day.atStartOfDay(FeedInfo.MARKET).toEpochSecond(), open, Math.max(open, close) + 300, Math.min(open, close) - 300, close, 1_000));
            }
            Collections.reverse(bars);
            return bars;
        }
    };

    @BeforeAll
    static void startJavaFx() {
        Fx.start();
    }

    @BeforeEach
    void start() {
        drawings = new Drawings(folder.resolve("drawings.json"), "real");
        drawings.showKeyLevels(false);
        stock = new StockDay(LadderPaneTest.noTrades(), DepthFeed.none(""), history);
        stock.load("AAPL");
        candles = stock.candles();
        candles.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
    }

    private void open(List<Study> studies) throws Exception {
        open(new ChartSetup(Timeframe.DAY, studies));
    }

    private void open(ChartSetup setup) throws Exception {
        Fx.run(() -> {
            pane = new ChartPane(setup, drawings, p -> {
            }, p -> {
            }, page -> {
            });
            stage = new Stage();
            stage.setScene(new Scene(pane, 900, 500));
            stage.show();
            pane.show(candles);
        });
        until("the levels", () -> {
            frame();
            return !button("Generate levels").isDisabled();
        });
        frame();
    }

    @AfterEach
    void close() throws Exception {
        Fx.run(stage::close);
    }

    private void frame() {
        assertDoesNotThrow(() -> Fx.run(() -> {
            stock.tick(List.of(pane.wanted()), false);
            pane.frame(System.nanoTime(), "[]", "[]");
        }));
    }

    /** The first one in sight whose text begins like this. */
    private ButtonBase button(String text) {
        return Stream.of(".button", ".toggle-button").flatMap(kind -> pane.lookupAll(kind).stream()).filter(n -> n.isVisible() && n instanceof Labeled l && l.getText() != null && l.getText().startsWith(text))
                .map(ButtonBase.class::cast).findFirst().orElse(null);
    }

    private void click(String text) throws Exception {
        Fx.run(() -> button(text).fire());
        frame();
    }

    private Object ask(String script) {
        Object[] answer = new Object[1];
        assertDoesNotThrow(() -> Fx.run(() -> answer[0] = ((WebView) pane.lookup(".web-view")).getEngine().executeScript(script)));
        return answer[0];
    }

    private static final String FOUND = "prices(found).sort((a, b) => a - b).join()";
    /** Those that the user can save. */
    private static final String OFFERED = "drawn.filter(s => s.offered).map(s => s.price).sort((a, b) => a - b).join()";

    private void untilFound(String prices) throws Exception {
        until(prices + " on the page", () -> {
            frame();
            return ask(FOUND).equals(prices);
        });
    }

    @Test
    void theStudyShowsTheTurnsAndTheLadderHasTheSame() throws Exception {
        open(Study.DEFAULT);
        untilFound(ALL);
        List<Pivots.Level> ladder = new ArrayList<>();
        Fx.run(() -> ladder.addAll(pane.study().levels()));
        assertEquals(PRICES, ladder.stream().map(Pivots.Level::price).sorted().toList());
        // A level of the user is not marked twice.
        Fx.run(() -> drawings.add("AAPL", new Drawing.Level(1_200_300)));
        untilFound(ALL.replace("120.03,", ""));
    }

    @Test
    void theyGoBackToTheBeginningHoweverFarBackTheChartGoes() throws Exception {
        open(Study.DEFAULT);
        untilFound(ALL);
        // There are no candles of 5 minutes at all.
        click("5m");
        untilFound(ALL);
        Fx.run(() -> assertTrue(pane.study().levels().stream().allMatch(l -> l.name().equals("PIVOT 1D"))));
        until("the button", () -> {
            frame();
            return !button("Generate levels").isDisabled();
        });
        click("Generate levels");
        assertEquals(ALL, ask(OFFERED));
    }

    /** What the study finds in candles of 5 minutes on a chart that goes back this far. */
    private List<Pivots.Level> study(Span span) throws Exception {
        open(new ChartSetup(Timeframe.M5, Study.DEFAULT).with(span));
        List<Pivots.Level> found = new ArrayList<>();
        until("levels from both", () -> {
            frame();
            found.clear();
            assertDoesNotThrow(() -> Fx.run(() -> found.addAll(pane.study().levels())));
            return Stream.of(Timeframe.DAY, Timeframe.M5).allMatch(t -> found.stream().anyMatch(l -> l.from().contains(t)));
        });
        close();
        start();
        return found;
    }

    @Test
    void aChartOfOneDayHasTheSameLevelsAsOneOfManyDays() throws Exception {
        // For 40 days the price goes up and down between $127 and $133, each time to another price.
        Random random = new Random(1);
        List<Bar> bars = new ArrayList<>();
        long price = 1_300_000;
        LocalDate today = LocalDate.now(FeedInfo.MARKET);
        for (int day = 40; day > 0; day--) {
            long opens = today.minusDays(day).atTime(9, 30).atZone(FeedInfo.MARKET).toEpochSecond();
            long goal = price;
            for (int i = 0; i < 78; i++) {
                if (i % 13 == 0) {
                    goal = 1_270_000 + random.nextInt(60_000);
                }
                long close = price + (goal - price) / 4;
                bars.add(Bar.of(opens + i * 300L, price, Math.max(price, close) + 300, Math.min(price, close) - 300, close, 1_000));
                price = close;
            }
        }
        minutes = bars;
        List<Pivots.Level> usual = study(Span.usual(Timeframe.M5));
        assertEquals(usual, study(Span.DAYS_1));
        assertEquals(usual, study(Span.DAYS_30));
    }

    @Test
    void theKeyLevelsMarkTheHighAndTheLowInView() throws Exception {
        open(Study.DEFAULT);
        assertEquals("", ask("edges.join()"), "they are switched off");
        Fx.run(() -> drawings.showKeyLevels(true));
        until("all of the chart", () -> {
            frame();
            return ask("edges.join()").equals("140.03,89.97") && ask("prices(foundHere()).sort((a, b) => a - b).join()").equals(BETWEEN);
        });
        ask("chart.timeScale().setVisibleLogicalRange({from: 22, to: 28})");
        until("only what is in view", () -> {
            frame();
            return !ask("edges.join()").equals("140.03,89.97");
        });
        assertEquals(ask("[Math.max(...rows.slice(22, 29).map(r => r[HIGH])), Math.min(...rows.slice(22, 29).map(r => r[LOW]))].join()"), ask("edges.join()"));
        Fx.run(() -> drawings.showKeyLevels(false));
        until("nothing", () -> {
            frame();
            return ask("edges.join()").equals("");
        });
    }

    @Test
    void generatedLevelsAreOnlyKeptOnceTheyAreSaved() throws Exception {
        open(List.of(Study.VOLUME));
        assertEquals("", ask(FOUND), "the study is off");
        click("Generate levels");
        assertEquals(ALL, ask(OFFERED));
        Fx.run(() -> assertEquals(List.of(), pane.study().levels(), "not on the ladder before they are saved"));
        assertNull(button("Generate levels"));
        assertEquals(List.of(), drawings.levels("AAPL"));
        click("Discard");
        assertEquals("", ask(OFFERED));
        assertEquals(List.of(), drawings.levels("AAPL"));
        click("Generate levels");
        click("Save " + PRICES.size() + " levels");
        assertEquals(PRICES, saved(drawings));
        assertEquals(PRICES, saved(new Drawings(folder.resolve("drawings.json"), "real")), "also at the next launch");
        assertEquals("", ask(OFFERED));
        assertEquals(PRICES.size(), ask("drawn.length"), "now they are the user's own");
        // Nothing is there twice.
        click("Generate levels");
        assertTrue(button("No new levels").isDisabled());
        click("Discard");
        assertEquals(PRICES, saved(drawings));
    }

    private static List<Long> saved(Drawings drawings) {
        return drawings.levels("AAPL").stream().sorted().toList();
    }

    /** What the page does when the user is done with the mouse at the level that was found at this price. */
    private void tell(String what, double price, String rest) {
        ask("alert('drawing " + what + " ' + drawn.find(s => s.offered && s.price === " + price + ").id + '" + rest + "')");
        frame();
    }

    @Test
    void theUserMovesRemovesAndSavesSingleOnesOfThem() throws Exception {
        open(List.of(Study.VOLUME));
        click("Generate levels");
        int count = PRICES.size();
        tell("level", 120.03, " 121.5000");
        tell("remove", 89.97, "");
        assertEquals(ALL.replace("89.97,", "").replace("120.03", "121.5"), ask(OFFERED));
        assertEquals(List.of(), saved(drawings), "nothing is saved yet");
        assertNotNull(button("Save " + (count - 1) + " levels"));
        tell("keep", 121.5, "");
        assertEquals(List.of(1_215_000L), saved(drawings));
        assertEquals(1, ask("drawn.filter(s => !s.offered).length"));
        // The user's own and the offered ones do not get mixed up.
        ask("alert('drawing remove ' + drawn.find(s => !s.offered).id)");
        frame();
        assertEquals(List.of(), saved(drawings));
        click("Save " + (count - 2) + " levels");
        assertEquals(PRICES.stream().filter(p -> p != 899_700 && p != 1_200_300).toList(), saved(drawings));
    }

    /** A mouse event in the page, without a screen. */
    private void mouse(EventType<MouseEvent> type, double x, double y, boolean shift) throws Exception {
        Fx.run(() -> {
            WebView web = (WebView) pane.lookup(".web-view");
            Point2D in = web.localToScene(x, y);
            Point2D at = web.localToScreen(x, y);
            boolean moves = type == MouseEvent.MOUSE_MOVED;
            Event.fireEvent(web, new MouseEvent(type, in.getX(), in.getY(), at.getX(), at.getY(), moves ? MouseButton.NONE : MouseButton.PRIMARY, moves ? 0 : 1,
                    shift, false, false, false, !moves && type != MouseEvent.MOUSE_RELEASED, false, false, false, false, true, null));
        });
    }

    /** Where this price is on the page. */
    private double height(double price) {
        return ((Number) ask("candles.priceToCoordinate(" + price + ")")).doubleValue();
    }

    private void clickAt(double x, double y, boolean shift) throws Exception {
        mouse(MouseEvent.MOUSE_MOVED, x, y, false);
        mouse(MouseEvent.MOUSE_PRESSED, x, y, shift);
        mouse(MouseEvent.MOUSE_RELEASED, x, y, shift);
    }

    private void drag(double x, double y, double to) throws Exception {
        mouse(MouseEvent.MOUSE_MOVED, x, y, false);
        mouse(MouseEvent.MOUSE_PRESSED, x, y, false);
        for (int i = 1; i <= 10; i++) {
            mouse(MouseEvent.MOUSE_DRAGGED, x, y + (to - y) * i / 10, false);
        }
        mouse(MouseEvent.MOUSE_RELEASED, x, to, false);
        frame();
    }

    private void press(KeyCode key) throws Exception {
        Fx.run(() -> Event.fireEvent(pane.getScene().getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, false, false, false, false)));
        frame();
    }

    /** A text box with the keyboard. It takes no room, or the chart would get another height. */
    private TextField textBox() throws Exception {
        TextField box = new TextField();
        box.setManaged(false);
        Fx.run(() -> {
            pane.getChildren().add(box);
            box.requestFocus();
        });
        return box;
    }

    /** Right of the newest candle, where nothing catches the mouse. */
    private static final double FREE = 800;

    /** Opens it with the study, and all of its levels on the page where the mouse can take hold of them. */
    private void openForTheMouse() throws Exception {
        open(Study.DEFAULT);
        untilFound(ALL);
        until("the lines", () -> {
            frame();
            return ask("prices(foundHere()).sort((a, b) => a - b).join()").equals(ALL);
        });
    }

    @Test
    void aPivotLevelThatTheUserDragsBecomesHisOwn() throws Exception {
        openForTheMouse();
        double to = height(112);
        drag(FREE, height(120.03), to);
        List<Long> levels = saved(drawings);
        assertEquals(1, levels.size());
        assertEquals(112, levels.getFirst() / 10_000.0, 0.5);
        untilFound(ALL.replace("120.03,", ""));
        Fx.run(() -> assertFalse(pane.study().levels().stream().anyMatch(l -> l.price() == 1_200_300), "nor on the ladder"));
        Drawings next = new Drawings(folder.resolve("drawings.json"), "real");
        assertEquals(levels, saved(next), "also at the next launch");
        assertEquals(Set.of(1_200_300L), next.hiddenPivots("AAPL"));
        // It can be moved again, like any other of his.
        drag(FREE, height(levels.getFirst() / 10_000.0), height(130));
        assertEquals(130, saved(new Drawings(folder.resolve("drawings.json"), "real")).getFirst() / 10_000.0, 0.5);
        assertEquals(1, saved(drawings).size());
    }

    @Test
    void aClickThatSlipsSelectsTheLineAndDoesNotMoveIt() throws Exception {
        openForTheMouse();
        double y = height(120.03) + 3;
        mouse(MouseEvent.MOUSE_MOVED, FREE, y, false);
        mouse(MouseEvent.MOUSE_PRESSED, FREE, y, false);
        mouse(MouseEvent.MOUSE_DRAGGED, FREE + 2, y - 2, false);
        mouse(MouseEvent.MOUSE_RELEASED, FREE + 2, y - 2, false);
        frame();
        assertEquals("p120.03", ask("[...picked].join()"));
        assertEquals(List.of(), saved(drawings));
        untilFound(ALL);
    }

    @Test
    void draggingALevelSidewaysMovesTheChart() throws Exception {
        openForTheMouse();
        ask("chart.timeScale().setVisibleLogicalRange({from: 30, to: 52})");
        until("the newest candles only", () -> {
            frame();
            return ((Number) ask("chart.timeScale().getVisibleLogicalRange().from")).doubleValue() > 25 && ask("prices(foundHere()).includes(120.03)").equals(true);
        });
        String view = "chart.timeScale().getVisibleLogicalRange().from";
        double y = height(120.03), before = ((Number) ask(view)).doubleValue();
        mouse(MouseEvent.MOUSE_MOVED, 300, y, false);
        mouse(MouseEvent.MOUSE_PRESSED, 300, y, false);
        for (int x = 300; x <= 500; x += 10) {
            mouse(MouseEvent.MOUSE_DRAGGED, x, y + 1, false);
        }
        mouse(MouseEvent.MOUSE_RELEASED, 500, y + 1, false);
        until("the older candles", () -> {
            frame();
            return ((Number) ask(view)).doubleValue() < before - 3;
        });
        assertEquals(List.of(), saved(drawings));
        untilFound(ALL);
        // The mouse is free again.
        assertEquals("true true 0", ask("[drag === null, pressed === null, picked.size].join(' ')"));
    }

    @Test
    void aClickInTheLadderEndsTheSelection() throws Exception {
        openForTheMouse();
        // Like the ladder's, it does not take the keyboard.
        Canvas ladder = new Canvas(10, 10);
        ladder.setManaged(false);
        Fx.run(() -> pane.getChildren().add(ladder));
        clickAt(FREE, height(120.03), false);
        assertEquals(1, ask("picked.size"));
        Fx.run(() -> Event.fireEvent(ladder, new MouseEvent(MouseEvent.MOUSE_PRESSED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                false, false, false, false, true, false, false, false, false, true, null)));
        assertEquals(0, ask("picked.size"));
        press(KeyCode.BACK_SPACE);
        untilFound(ALL);
        assertEquals(Set.of(), drawings.hiddenPivots("AAPL"));
    }

    @Test
    void aDragDoesNotDrawTheWholeChartWithEachMove() throws Exception {
        openForTheMouse();
        mouse(MouseEvent.MOUSE_MOVED, FREE, height(120.03), false);
        mouse(MouseEvent.MOUSE_PRESSED, FREE, height(120.03), false);
        frame();
        ask("window.whole = 0; const all = sketch.redraw; sketch.redraw = () => { whole++; all(); }");
        for (double price = 119; price > 110; price--) {
            mouse(MouseEvent.MOUSE_DRAGGED, FREE, height(price), false);
            // Its price on the scale is where the mouse is.
            assertEquals(height(price), ((Number) ask("parseFloat(get('moving').style.top) + 8")).doubleValue(), 6);
            assertEquals(ask("candles.priceFormatter().format(drag.shape.price)"), ask("get('moving').textContent"));
        }
        assertEquals(0, ask("whole"));
        // The app finds other levels while the mouse holds this one.
        ask("levels([100.03, 140.03], foundInk, edgeInk, beside)");
        assertEquals("p100.03,p120.03,p140.03", ask("found.map(s => s.id).sort().join()"));
        assertEquals("block", ask("get('moving').style.display"));
        mouse(MouseEvent.MOUSE_RELEASED, FREE, height(110), false);
        assertEquals("none", ask("get('moving').style.display"));
        assertEquals(1, saved(drawings).size());
    }

    @Test
    void aPivotLevelCanBeKeptOrRemovedAndBroughtBack() throws Exception {
        openForTheMouse();
        mouse(MouseEvent.MOUSE_MOVED, FREE, height(104.97), false);
        assertEquals("block block", ask("[get('remove'), get('keep')].map(b => b.style.display).join(' ')"));
        ask("get('keep').click()");
        frame();
        assertEquals(List.of(1_049_700L), saved(drawings));
        untilFound(ALL.replace("104.97,", ""));
        mouse(MouseEvent.MOUSE_MOVED, FREE, height(120.03), false);
        ask("get('remove').click()");
        untilFound(ALL.replace("104.97,120.03,", ""));
        assertEquals(List.of(1_049_700L), saved(drawings));
        Fx.run(() -> drawings.showPivots("AAPL"));
        untilFound(ALL.replace("104.97,", ""));
    }

    @Test
    void severalSelectedLinesGoAtOnce() throws Exception {
        openForTheMouse();
        // One below all others, and a line that only is in the upper left.
        Fx.run(() -> drawings.add("AAPL", new Drawing.Level(950_000), new Drawing.Level(1_100_000)));
        until("the user's own", () -> {
            frame();
            return ask("drawn.length").equals(2);
        });
        TextField typing = textBox();
        clickAt(FREE, height(95), true);
        clickAt(FREE, height(120.03), true);
        clickAt(FREE, height(140.03), true);
        clickAt(FREE, height(110), true);
        clickAt(FREE, height(110), true);
        assertEquals("3 selected", ask("get('count').textContent"));
        assertEquals("block", ask("get('picked').style.display"));
        Fx.run(() -> assertFalse(typing.isFocused(), "the Delete key is for the chart now"));
        long version = drawings.version();
        press(KeyCode.DELETE);
        assertEquals(version + 1, drawings.version(), "one change, and one save");
        assertEquals(List.of(1_100_000L), saved(new Drawings(folder.resolve("drawings.json"), "real")));
        untilFound("89.97,100.03,104.97");
        assertEquals("none", ask("get('picked').style.display"));
    }

    @Test
    void theButtonRemovesSelectedLevelsThatAreNotSavedYet() throws Exception {
        open(List.of(Study.VOLUME));
        click("Generate levels");
        until("the lines", () -> {
            frame();
            return ask("drawn.length").equals(PRICES.size()) && ask("reach(drawn[0]) !== null").equals(true);
        });
        clickAt(FREE, height(104.97), true);
        clickAt(FREE, height(120.03), true);
        ask("get('bulk').click()");
        frame();
        assertEquals("89.97,100.03,140.03", ask(OFFERED));
        assertNotNull(button("Save 3 levels"));
        assertEquals(List.of(), saved(drawings));
    }

    @Test
    void theSelectionEndsWithEscapeAClickBesideItOrWhenTheUserTypes() throws Exception {
        openForTheMouse();
        TextField typing = textBox();
        for (Runnable end : List.<Runnable>of(() -> assertDoesNotThrow(() -> press(KeyCode.ESCAPE)), () -> assertDoesNotThrow(() -> clickAt(FREE, height(112), false)),
                () -> assertDoesNotThrow(() -> Fx.run(typing::requestFocus)))) {
            // A single click selects one.
            clickAt(FREE, height(104.97), false);
            clickAt(FREE, height(120.03), false);
            assertEquals("p120.03", ask("[...picked].join()"));
            end.run();
            assertEquals(0, ask("picked.size"));
        }
        // A key for the text box is not for the chart.
        press(KeyCode.DELETE);
        untilFound(ALL);
        // Moving the chart keeps the selection.
        clickAt(FREE, height(104.97), false);
        drag(FREE, height(112), height(115));
        assertEquals(1, ask("picked.size"));
    }

    @Test
    void theChartComesBackAfterAnErrorOnThePage() throws Exception {
        open(Study.DEFAULT);
        untilFound(ALL);
        ask("shapes = null; window.broken = true");
        Fx.run(() -> drawings.add("AAPL", new Drawing.Level(1_120_000)));
        until("a new page", () -> {
            frame();
            return ask("typeof broken").equals("undefined") && ask("typeof candleScale").equals("function");
        });
        untilFound(ALL);
        assertEquals(1, ask("drawn.length"));
    }

    @Test
    void noOtherPageTakesThePlaceOfTheChart() throws Exception {
        open(Study.DEFAULT);
        untilFound(ALL);
        // A link that is dropped on the chart, and one that the user begins to drag, such as the logo.
        for (String kind : List.of("dragstart", "dragover", "drop")) {
            assertEquals(false, ask("document.body.dispatchEvent(new Event('" + kind + "', {bubbles: true, cancelable: true}))"), kind);
        }
        Fx.run(() -> ((WebView) pane.lookup(".web-view")).getEngine().loadContent("<p>another page"));
        until("the chart again", () -> ask("typeof candleScale").equals("function"));
        untilFound(ALL);
    }

    @Test
    void afterTheLastOfThemTheButtonIsBack() throws Exception {
        open(List.of(Study.VOLUME));
        click("Generate levels");
        for (long price : PRICES) {
            assertNull(button("Generate"));
            tell(price == 1_400_300 ? "keep" : "remove", price / 10_000.0, "");
        }
        assertNull(button("Save"));
        assertNotNull(button("Generate levels"));
        assertEquals(List.of(1_400_300L), saved(drawings));
    }

    @Test
    void theyStayWithAnotherTimeframeButNotWithAnotherStock() throws Exception {
        open(List.of(Study.VOLUME));
        click("Generate levels");
        tell("remove", 89.97, "");
        click("5m");
        assertNotNull(button("Save"), "what the user changed is not lost");
        click("1D");
        until("them again", () -> {
            frame();
            return ask(OFFERED).equals(ALL.replace("89.97,", ""));
        });
        Fx.run(() -> pane.show(null));
        assertNull(button("Save"));
        assertTrue(button("Generate levels").isDisabled());
        assertEquals(List.of(), drawings.levels("AAPL"));
    }
}
