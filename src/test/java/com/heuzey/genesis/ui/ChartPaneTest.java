package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawing;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Pivots;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.Bar;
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
import java.util.stream.Stream;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** A daily chart whose price goes from $100 up and down between $90 and $140, and the levels that Genesis finds in it. */
class ChartPaneTest {

    private static final long[] CORNERS = {1_000_000, 900_000, 1_200_000, 1_050_000, 1_400_000, 1_280_000};

    @TempDir
    private Path folder;
    private Drawings drawings;
    private Candles candles;
    private ChartPane pane;
    private Stage stage;

    private final PriceHistory history = new PriceHistory() {
        @Override
        public List<Bar> minutes(String symbol, int size, Instant from) {
            return List.of();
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
        candles = new Candles("AAPL", history, null);
        candles.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
    }

    private void open(List<Study> studies) throws Exception {
        Fx.run(() -> {
            pane = new ChartPane(new ChartSetup(Timeframe.DAY, studies), drawings, p -> {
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
            candles.tick(List.of(pane.wanted()));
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

    private static final String FOUND = "found.map(l => l[1] + l[0]).join()";

    @Test
    void theStudyShowsTheHighTheLowAndTheTurns() throws Exception {
        open(Study.DEFAULT);
        until("them on the page", () -> {
            frame();
            return ask(FOUND).equals("LOW89.97,104.97,120.03,HIGH140.03");
        });
        assertEquals(false, ask("offered"));
        List<Pivots.Level> ladder = new ArrayList<>();
        Fx.run(() -> ladder.addAll(pane.study().levels()));
        assertEquals(List.of(899_700L, 1_049_700L, 1_200_300L, 1_400_300L), ladder.stream().map(Pivots.Level::price).toList(), "the same for the ladder");
        // A level of the user is not marked twice.
        Fx.run(() -> drawings.add("AAPL", new Drawing.Level(1_200_300)));
        until("the next frame", () -> {
            frame();
            return ask(FOUND).equals("LOW89.97,104.97,HIGH140.03");
        });
    }

    @Test
    void theKeyLevelsMarkTheHighAndTheLowInView() throws Exception {
        open(Study.DEFAULT);
        assertEquals("", ask("edges.join()"), "they are switched off");
        Fx.run(() -> drawings.showKeyLevels(true));
        until("all of the chart", () -> {
            frame();
            return ask("edges.join()").equals("140.03,89.97") && ask("foundHere().map(l => l[0]).join()").equals("104.97,120.03");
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
        assertEquals("LOW89.97,104.97,120.03,HIGH140.03", ask(FOUND));
        assertEquals(true, ask("offered"));
        Fx.run(() -> assertEquals(Pivots.NONE, pane.study(), "not on the ladder before they are saved"));
        assertNull(button("Generate levels"));
        assertEquals(List.of(), drawings.levels("AAPL"));
        click("Discard");
        assertEquals("", ask(FOUND));
        assertEquals(List.of(), drawings.levels("AAPL"));
        click("Generate levels");
        click("Save 4 levels");
        List<Long> saved = List.of(899_700L, 1_049_700L, 1_200_300L, 1_400_300L);
        assertEquals(saved, drawings.levels("AAPL"));
        assertEquals(saved, new Drawings(folder.resolve("drawings.json"), "real").levels("AAPL"), "also at the next launch");
        assertEquals("", ask(FOUND));
        assertEquals("89.97,104.97,120.03,140.03", ask("drawn.map(s => s.price).join()"), "now they are the user's own");
        // Nothing is there twice.
        click("Generate levels");
        assertTrue(button("No new levels").isDisabled());
        click("Discard");
        assertEquals(saved, drawings.levels("AAPL"));
    }

    @Test
    void anotherTimeframeOrStockPutsThemAway() throws Exception {
        open(List.of(Study.VOLUME));
        click("Generate levels");
        click("5m");
        assertNull(button("Save"));
        assertNull(button("Generate"), "they come from daily candles");
        click("1D");
        until("the levels", () -> {
            frame();
            return !button("Generate levels").isDisabled();
        });
        click("Generate levels");
        Fx.run(() -> pane.show(null));
        assertNull(button("Save"));
        assertTrue(button("Generate levels").isDisabled());
        assertEquals(List.of(), drawings.levels("AAPL"));
    }
}
