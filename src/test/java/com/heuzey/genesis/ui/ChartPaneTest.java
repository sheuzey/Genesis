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
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Labeled;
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

    private static final String FOUND = "found.slice().sort((a, b) => a - b).join()";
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
            return ask("edges.join()").equals("140.03,89.97") && ask("foundHere().sort((a, b) => a - b).join()").equals(BETWEEN);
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
