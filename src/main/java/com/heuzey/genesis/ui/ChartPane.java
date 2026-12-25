package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartRow;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Indicators;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import tools.jackson.databind.node.ArrayNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/**
 * One chart, with its own timeframe and studies. TradingView's Lightweight Charts draws it in a web view, from chart.html
 * and chart.js, which load nothing from the internet. All numbers are worked out here, not there.
 */
final class ChartPane extends BorderPane {

    /** Drawing costs far more processor time than the ladder does. */
    private static final long DRAW_EVERY = 250_000_000L;
    /** More changed candles than this are sent as a whole new chart. */
    private static final int FEW = 5;
    private static final URI TRADING_VIEW = URI.create("https://www.tradingview.com/");
    private static final String PAGE = resource("chart.html").replace("/*LIBRARY*/", resource("lightweight-charts.js"))
            .replace("/*CHART*/", resource("chart.js"));

    /** Two arrows to opposite corners. A letter for this is far too small. */
    private static final String OUTWARD = "M7 1 H11 V5 M11 1 L7.2 4.8 M5 11 H1 V7 M1 11 L4.8 7.2";
    private static final String INWARD = "M11 5 H7 V1 M7 5 L11 1 M1 7 H5 V11 M5 7 L1 11";

    private final FlowBar header;
    private final Button size = new Button();
    private final WebEngine engine;
    private final Label message = new Label();
    private boolean ready;
    private long nextDraw;

    private ChartSetup setup;
    /** The MACD's part of the height. The user drags it on the page, which then tells. */
    private double macd;
    /** Null without a symbol. */
    private Candles candles;

    /**
     * The candles before today with their studies, also as text for the page. They only change when they are read again,
     * so this is worked out once.
     */
    private record Past(List<Bar> bars, List<ChartRow> rows, Indicators after, String text) {
    }

    private static final Past NONE = new Past(List.of(), List.of(), null, "");

    /** Null until it is worked out for the current setup. */
    private Past past;
    /** What {@link #prepare} is busy with or was last asked for. */
    private List<Bar> preparing;

    // What the page shows now.
    private List<Study> drawnStudies;
    private long drawnVersion = -1;
    private List<ChartRow> drawnPast = List.of();
    private List<ChartRow> drawnToday = List.of();
    private String drawnMarks = "[]";
    /** A new symbol or timeframe begins at the newest candle. Otherwise the view stays where the user put it. */
    private boolean jump = true;

    /** @param expand makes this chart fill the window, or puts it back */
    ChartPane(ChartSetup setup, Consumer<ChartPane> expand, Consumer<ChartPane> close, Consumer<URI> browser) {
        this.setup = setup;
        macd = setup.macd();
        Label grip = new Label("⠿");
        grip.setPadding(new Insets(0, 4, 0, 0));
        grip.setStyle(Look.textFill(Look.MUTED));
        grip.setTooltip(new Tooltip("Drag to move this chart next to another one"));
        header = new FlowBar(4, new Insets(8, 10, 8, 10)).left(grip);
        ToggleGroup group = new ToggleGroup();
        for (Timeframe t : Timeframe.values()) {
            ToggleButton b = new ToggleButton(t.label());
            Look.small(b);
            b.setToggleGroup(group);
            b.setSelected(t == setup.timeframe());
            b.setOnAction(e -> {
                // Clicking the chosen one must not switch it off.
                b.setSelected(true);
                choose(new ChartSetup(t, this.setup.studies()));
            });
            header.left(b);
        }
        Button shut = new Button("×");
        Look.small(size, shut);
        size.setOnAction(e -> expand.accept(this));
        expanded(false);
        shut.setTooltip(new Tooltip("Close this chart"));
        shut.setOnAction(e -> close.accept(this));
        header.left(new StudyMenu(setup.studies(), s -> choose(new ChartSetup(this.setup.timeframe(), s)))).right(size, shut);
        header.setCursor(Cursor.OPEN_HAND);
        setTop(header);

        WebView view = new WebView();
        view.setContextMenuEnabled(false);
        // Typing belongs to the symbol and quantity boxes.
        view.setFocusTraversable(false);
        view.setMinSize(0, 0);
        // Its own preferred size would push the other views aside.
        view.setPrefSize(100, 100);
        engine = view.getEngine();
        engine.setCreatePopupHandler(features -> null);
        engine.setOnAlert(e -> {
            if (e.getData().equals("tradingview")) {
                browser.accept(TRADING_VIEW);
            } else if (e.getData().startsWith("macd ")) {
                macd = Double.parseDouble(e.getData().substring(5));
            }
        });
        engine.getLoadWorker().stateProperty().addListener((o, before, now) -> ready = now == Worker.State.SUCCEEDED);
        engine.loadContent(PAGE);
        message.setMouseTransparent(true);
        message.setWrapText(true);
        message.setStyle("-fx-background-color: " + Look.PANEL + "; -fx-background-radius: 6; -fx-padding: 6 12 6 12;" + Look.textFill(Look.MUTED));
        message.visibleProperty().bind(message.textProperty().isNotEmpty());
        setCenter(new StackPane(view, message));
        setMinSize(0, 0);
        setStyle("-fx-background-color: " + Look.BACKGROUND + ";");
    }

    private static String resource(String name) {
        try (InputStream in = ChartPane.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Drag it to move the chart. */
    FlowBar header() {
        return header;
    }

    ChartSetup setup() {
        return new ChartSetup(setup.timeframe(), setup.studies(), macd);
    }

    /** Whether it fills the window now. */
    void expanded(boolean on) {
        String help = on ? "Back to the ladder and the other charts" : "Fill the window with this chart";
        size.setTooltip(new Tooltip(help));
        size.setAccessibleText(help);
        SVGPath arrows = new SVGPath();
        arrows.setContent(on ? INWARD : OUTWARD);
        arrows.setFill(null);
        arrows.setStroke(Color.web(Look.TEXT));
        arrows.setStrokeWidth(1.3);
        size.setGraphic(arrows);
    }

    /** @param newCandles null to show nothing */
    void show(Candles newCandles) {
        candles = newCandles;
        jump = true;
        redraw();
    }

    private void choose(ChartSetup chosen) {
        jump |= chosen.timeframe() != setup.timeframe();
        setup = chosen;
        redraw();
    }

    private void redraw() {
        past = null;
        preparing = null;
        drawnVersion = -1;
        nextDraw = 0;
    }

    /** For when it is gone for good. */
    void close() {
        ready = false;
        engine.load(null);
    }

    /**
     * Draws what is new, a few times a second at most.
     *
     * @param marks the lines to draw at a price, as JSON
     * @return false if it had nothing to do
     */
    boolean frame(long now, String marks) {
        if (!ready || now < nextDraw) {
            return false;
        }
        // Read the version first: a change that lands during this frame is then drawn in the next one.
        long version = candles == null ? 0 : candles.version();
        boolean marksChanged = !marks.equals(drawnMarks);
        if (version == drawnVersion && !marksChanged) {
            return false;
        }
        nextDraw = now + DRAW_EVERY;
        if (version != drawnVersion && candles()) {
            drawnVersion = version;
        }
        if (marksChanged && drawnStudies != null) {
            drawnMarks = marks;
            call("mark", marks);
        }
        return true;
    }

    /** Returns false if it has to wait for {@link #prepare}. Until then the page stays as it is. */
    private boolean candles() {
        if (candles == null) {
            message.setText(Look.NO_SYMBOL);
            draw(NONE, List.of());
            return true;
        }
        String why = candles.message(setup.timeframe());
        message.setText(why == null ? "" : why);
        List<Bar> before = candles.past(setup.timeframe());
        if (before == null) {
            draw(NONE, List.of());
            return true;
        }
        if (past == null || past.bars() != before) {
            prepare(before);
            return false;
        }
        draw(past, past.after().copy().add(candles.today(setup.timeframe())));
        return true;
    }

    /** Works out thousands of candles on another thread, because the ladder cannot draw while this one is busy. */
    private void prepare(List<Bar> before) {
        if (before == preparing) {
            return;
        }
        preparing = before;
        ChartSetup asked = setup;
        Thread.ofVirtual().start(() -> {
            Indicators after = new Indicators(asked);
            List<ChartRow> rows = after.add(before);
            Past done = new Past(before, rows, after, text(rows));
            Platform.runLater(() -> {
                if (preparing == before && setup == asked) {
                    past = done;
                    nextDraw = 0;
                }
            });
        });
    }

    private void draw(Past earlier, List<ChartRow> today) {
        if (!setup.studies().equals(drawnStudies)) {
            call("setup", studies() + "," + macd);
            drawnStudies = setup.studies();
            drawnPast = List.of();
            drawnToday = List.of();
        }
        List<ChartRow> before = earlier.rows();
        int same = 0;
        while (same < Math.min(today.size(), drawnToday.size()) && today.get(same).equals(drawnToday.get(same))) {
            same++;
        }
        boolean few = before == drawnPast && today.size() - same <= FEW && today.size() >= drawnToday.size();
        boolean empty = before.isEmpty() && today.isEmpty();
        if (few && !(jump && !empty)) {
            if (same < today.size()) {
                call("update", "[" + text(today.subList(same, today.size())) + "]");
            }
        } else {
            long price = empty ? Px.DOLLAR : (today.isEmpty() ? before : today).getLast().bar().close();
            call("show", "[" + earlier.text() + text(today) + "]," + (setup.timeframe() != Timeframe.DAY) + "," + (Px.tick(price) == 1 ? 4 : 2) + "," + jump);
            // An empty chart is only a pause on the way to the next one.
            jump &= empty;
        }
        drawnPast = before;
        drawnToday = today;
    }

    private void call(String function, String arguments) {
        engine.executeScript(function + "(" + arguments + ")");
    }

    private String studies() {
        ArrayNode all = Json.MAPPER.createArrayNode();
        int column = 6;
        for (Study s : setup.studies()) {
            all.addObject().put("kind", s.kind().name()).put("name", s.label()).put("color", StudyMenu.color(s)).put("column", column);
            column += s.values();
        }
        return all.toString();
    }

    private static String text(List<ChartRow> rows) {
        StringBuilder all = new StringBuilder();
        rows.forEach(r -> write(r, all));
        return all.toString();
    }

    private static void write(ChartRow r, StringBuilder to) {
        Bar b = r.bar();
        to.append('[').append(b.time() + FeedInfo.MARKET.getRules().getOffset(Instant.ofEpochSecond(b.time())).getTotalSeconds());
        for (long price : new long[]{b.open(), b.high(), b.low(), b.close()}) {
            to.append(',').append((double) price / Px.DOLLAR);
        }
        to.append(',').append(b.volume());
        for (double value : r.values()) {
            to.append(',');
            if (Double.isNaN(value)) {
                to.append("null");
            } else {
                to.append(Math.round(value * 100) / (100.0 * Px.DOLLAR));
            }
        }
        // JavaScript ignores a comma after the last entry.
        to.append("],");
    }
}
