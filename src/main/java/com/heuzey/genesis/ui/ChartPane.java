package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartRow;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawing;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Indicators;
import com.heuzey.genesis.chart.Slice;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.chart.Timeline;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * One chart, with its own timeframe and studies. TradingView's Lightweight Charts draws it in a web view, from chart.html
 * and chart.js, which load nothing from the internet. All numbers are worked out here, not there.
 */
final class ChartPane extends DockedPane {

    /** Drawing costs far more processor time than the ladder does. */
    private static final long DRAW_EVERY = 250_000_000L;
    /** More changed candles than this are sent as a whole new chart. */
    private static final int FEW = 5;
    private static final URI TRADING_VIEW = URI.create("https://www.tradingview.com/");
    private static final String PAGE = resource("chart.html").replace("/*LIBRARY*/", resource("lightweight-charts.js"))
            .replace("/*CHART*/", resource("chart.js"));

    private final WebView web = new WebView();
    private final WebEngine engine = web.getEngine();
    private final Label message = new Label();
    private final Drawings drawings;
    private final ToggleGroup tools = new ToggleGroup();
    private final ColorPicker color = new ColorPicker();
    /** True while the page puts a tool away by itself. */
    private boolean finished;
    /** At the left edge, where the older candles will be. */
    private final Label older = new Label();
    private boolean ready;
    private long nextDraw;

    private ChartSetup setup;
    /** The MACD's part of the height. The user drags it on the page, which then tells. */
    private double macd;
    /** Null without a symbol. */
    private Candles candles;

    /** All known candles before today with their studies. They only change when more are read, so this is worked out once. */
    private record Past(List<Bar> bars, List<ChartRow> rows, Indicators after) {
    }

    /** What the page gets of them, also as text. */
    private record Part(Past past, Slice slice, String text) {
        /** Whether today follows it. */
        boolean isNewest() {
            return slice.to() == past.rows.size();
        }

        int size() {
            return slice.to() - slice.from();
        }
    }

    /** What the user looks at: the time of the candle in the middle, and how many fit. */
    private record View(long middle, int count) {
    }

    /** Until the page tells, for the newest candles. */
    private static final View NEWEST = new View(Long.MAX_VALUE, 200);

    /** Null until it is worked out for the current setup. */
    private Part part;
    private View view = NEWEST;
    private boolean viewChanged;
    /** What {@link #prepare} is busy with, or null. */
    private Object preparing;

    // What the page shows now.
    private List<Study> drawnStudies;
    private long drawnVersion = -1;
    /** Null if it is empty. */
    private Part drawnPart;
    private List<ChartRow> drawnToday = List.of();
    private String drawnMarks = "[]";
    private long drawnDrawings = -1;
    private String drawnShapes = "";
    /** Today's candles, as last read. */
    private List<Bar> today = List.of();
    /** A new symbol or timeframe begins at the newest candle. Otherwise the view stays where the user put it. */
    private boolean jump = true;

    ChartPane(ChartSetup setup, Drawings drawings, Consumer<DockedPane> expand, Consumer<DockedPane> close, Consumer<URI> browser) {
        super("this chart", expand, close);
        this.setup = setup;
        this.drawings = drawings;
        macd = setup.macd();
        header(controls());

        web.setContextMenuEnabled(false);
        // Typing belongs to the symbol and quantity boxes.
        web.setFocusTraversable(false);
        web.setMinSize(0, 0);
        // Its own preferred size would push the other views aside.
        web.setPrefSize(100, 100);
        engine.setCreatePopupHandler(features -> null);
        engine.setOnAlert(e -> {
            if (e.getData().equals("tradingview")) {
                browser.accept(TRADING_VIEW);
            } else {
                onMessage(e.getData().split(" "));
            }
        });
        engine.getLoadWorker().stateProperty().addListener((o, before, now) -> ready = now == Worker.State.SUCCEEDED);
        engine.loadContent(PAGE);
        for (Label l : List.of(message, older)) {
            l.setMouseTransparent(true);
            l.setWrapText(true);
            l.setStyle("-fx-background-color: " + Look.PANEL + "; -fx-background-radius: 6; -fx-padding: 6 12 6 12;" + Look.textFill(Look.MUTED));
            l.visibleProperty().bind(l.textProperty().isNotEmpty());
        }
        StackPane.setAlignment(older, Pos.CENTER_LEFT);
        StackPane.setMargin(older, new Insets(0, 80, 0, 10));
        setCenter(new StackPane(web, message, older));
    }

    /** The timeframes, the studies, and the tools to draw with. */
    private Node[] controls() {
        List<Node> controls = new ArrayList<>();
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
            controls.add(b);
        }
        controls.add(new StudyMenu(setup.studies(), s -> choose(new ChartSetup(this.setup.timeframe(), s))));
        controls.add(tool("level", "M1 6 H5 M9 6 H13 M5 6 a2 2 0 1 0 4 0 a2 2 0 1 0 -4 0", """
                Draw a price level: click its price on the chart.
                It snaps to the open, high, low or close of a candle. Hold Option to place it freely.
                Drag it to move it, and point at it for the × that removes it."""));
        controls.add(tool("line", "M2.5 9.5 L11.5 2.5 M1 11 h3 v-3 h-3 z M10 4 h3 v-3 h-3 z", """
                Draw a line: click two points, and it goes on to both sides.
                It snaps to the open, high, low or close of a candle. Hold Option to place it freely.
                Drag it or one of its ends to move it, and point at it for the × that removes it."""));
        tools.selectedToggleProperty().addListener((o, before, now) -> {
            if (ready && !finished) {
                call("draw", now == null ? "null" : "'" + now.getUserData() + "'");
            }
        });
        color.setValue(Color.web(drawings.color()));
        color.valueProperty().addListener((o, before, now) -> drawings.color(hex(now)));
        // Only the color itself, without its name.
        color.setStyle("-fx-color-label-visible: false; -fx-font-size: 11;");
        color.setTooltip(new Tooltip("Color of your price levels and lines, on all charts and the ladder"));
        color.setAccessibleText("Color of your price levels and lines");
        controls.add(color);
        return controls.toArray(Node[]::new);
    }

    /** What the page tells: a word, and the numbers that belong to it. */
    private void onMessage(String[] words) {
        switch (words[0]) {
            case "latest" -> showNewest();
            case "macd" -> macd = Double.parseDouble(words[1]);
            case "view" -> look(Integer.parseInt(words[1]), Integer.parseInt(words[2]));
            case "drawn" -> {
                finished = true;
                tools.selectToggle(null);
                finished = false;
            }
            case "drawing" -> change(words);
            default -> {
            }
        }
    }

    /** A button for something to draw. A second click on it puts the tool away. */
    private ToggleButton tool(String kind, String shape, String help) {
        ToggleButton b = new ToggleButton(null, Look.icon(shape, 1.2));
        Look.small(b);
        b.setUserData(kind);
        b.setToggleGroup(tools);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleText(help);
        return b;
    }

    private static String hex(Color c) {
        return String.format("#%02x%02x%02x", Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255));
    }

    private static String resource(String name) {
        try (InputStream in = ChartPane.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    ChartSetup setup() {
        return new ChartSetup(setup.timeframe(), setup.studies(), macd);
    }

    /** @param newCandles null to show nothing */
    void show(Candles newCandles) {
        candles = newCandles;
        showNewest();
    }

    private void choose(ChartSetup chosen) {
        boolean other = chosen.timeframe() != setup.timeframe();
        setup = chosen;
        if (other) {
            showNewest();
        } else {
            redraw();
        }
    }

    private void showNewest() {
        jump = true;
        view = NEWEST;
        redraw();
    }

    /**
     * The page tells what the user looks at now.
     *
     * @param middle a place among the candles that the page has
     */
    private void look(int middle, int count) {
        if (drawnPart == null || jump) {
            return;
        }
        int later = middle - drawnPart.size();
        if (later < drawnToday.size()) {
            view = new View((later < 0 ? drawnPart.past.rows.get(drawnPart.slice.to() + later) : drawnToday.get(later)).bar().time(), count);
            viewChanged = true;
        }
    }

    private void redraw() {
        part = null;
        preparing = null;
        drawnVersion = -1;
        nextDraw = 0;
    }

    @Override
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
        boolean shapesChanged = drawings.version() != drawnDrawings;
        if (version == drawnVersion && !viewChanged && !marksChanged && !shapesChanged) {
            return false;
        }
        nextDraw = now + DRAW_EVERY;
        if ((version != drawnVersion || viewChanged) && candles()) {
            drawnVersion = version;
            viewChanged = false;
        }
        if (marksChanged && drawnStudies != null) {
            drawnMarks = marks;
            call("mark", marks);
        }
        if (shapesChanged) {
            // It can come from another chart.
            color.setValue(Color.web(drawings.color()));
        }
        if (drawnPart != null) {
            drawnDrawings = drawings.version();
            shapes();
        }
        return true;
    }

    // What the user drew

    /** The page wants places among its own candles, and those change with each part it gets. */
    private void shapes() {
        Timeline all = timeline();
        int first = drawnPart.slice.from();
        ArrayNode shapes = Json.MAPPER.createArrayNode();
        drawings.of(candles.symbol()).forEach((number, d) -> {
            ObjectNode shape = shapes.addObject().put("id", number);
            switch (d) {
                case Drawing.Level(long price) -> shape.put("price", (double) price / Px.DOLLAR);
                case Drawing.Line(Drawing.Point from, Drawing.Point to) -> {
                    ArrayNode ends = shape.putArray("ends");
                    for (Drawing.Point p : new Drawing.Point[]{from, to}) {
                        ends.addArray().add(Math.round((all.place(p.time()) - first) * 10_000) / 10_000.0).add((double) p.price() / Px.DOLLAR);
                    }
                }
            }
        });
        String text = shapes + ", '" + drawings.color() + "'";
        if (!text.equals(drawnShapes)) {
            drawnShapes = text;
            call("shapes", text);
        }
    }

    private Timeline timeline() {
        return new Timeline(setup.timeframe(), drawnPart.past.bars, today);
    }

    /**
     * The user drew, moved or removed something.
     *
     * @param words "drawing", what happened, and its numbers. A point is a place on the page and a price
     */
    private void change(String[] words) {
        if (drawnPart == null || candles == null) {
            return;
        }
        String symbol = candles.symbol();
        long number = words[1].equals("add") ? 0 : Long.parseLong(words[2]);
        Drawing old = drawings.of(symbol).get(number);
        switch (words[1]) {
            case "add" -> drawings.add(symbol, words.length == 3 ? new Drawing.Level(price(words[2])) : new Drawing.Line(point(words, 2), point(words, 4)));
            case "remove" -> drawings.remove(symbol, number);
            case "level" -> drawings.replace(symbol, number, new Drawing.Level(price(words[3])));
            // The other end keeps its exact time, which can be between two candles of this chart.
            case "from" -> {
                if (old instanceof Drawing.Line(Drawing.Point from, Drawing.Point to)) {
                    drawings.replace(symbol, number, new Drawing.Line(point(words, 3), to));
                }
            }
            case "to" -> {
                if (old instanceof Drawing.Line(Drawing.Point from, Drawing.Point to)) {
                    drawings.replace(symbol, number, new Drawing.Line(from, point(words, 3)));
                }
            }
            case "both" -> drawings.replace(symbol, number, new Drawing.Line(point(words, 3), point(words, 5)));
            default -> throw new IllegalArgumentException(words[1]);
        }
        nextDraw = 0;
    }

    private Drawing.Point point(String[] words, int at) {
        return new Drawing.Point(timeline().time(drawnPart.slice.from() + Double.parseDouble(words[at])), price(words[at + 1]));
    }

    private static long price(String text) {
        return Math.max(1, Px.of(new BigDecimal(text)));
    }

    /** Returns false if it is not done, because it waits for {@link #prepare} or the mouse. */
    private boolean candles() {
        older.setText("");
        if (candles == null) {
            message.setText(Look.NO_SYMBOL);
            draw(null, List.of());
            return true;
        }
        String why = candles.message(setup.timeframe());
        message.setText(why != null ? why : drawings.problem() != null ? drawings.problem() : "");
        List<Bar> before = candles.past(setup.timeframe());
        if (before == null) {
            draw(null, List.of());
            return true;
        }
        int middle = part == null ? 0 : Timeline.find(part.past.bars, view.middle);
        boolean enough = part != null && part.past.bars == before && part.slice.covers(middle, view.count, before.size());
        // The page would lose its place if its candles changed during a drag.
        boolean held = part != null && drawnPart != null && web.isPressed();
        if (!enough && !held && (part == null || part == drawnPart)) {
            prepare(before);
            return false;
        }
        Part shown = held ? drawnPart : part;
        today = candles.today(setup.timeframe());
        draw(shown, shown.isNewest() ? shown.past.after.copy().add(today) : List.of());
        if (Slice.isNearStart(middle, view.count)) {
            candles.wantOlder(setup.timeframe());
        }
        // Nobody has to know while the edge is out of sight.
        String waiting = middle > view.count / 2 ? null : candles.olderMessage(setup.timeframe());
        older.setText(waiting == null || why != null ? "" : waiting);
        return enough && !held;
    }

    /** Works out thousands of candles on another thread, because the ladder cannot draw while this one is busy. */
    private void prepare(List<Bar> before) {
        if (preparing != null) {
            return;
        }
        Object job = new Object();
        preparing = job;
        ChartSetup asked = setup;
        View wanted = view;
        Past known = part != null && part.past.bars == before ? part.past : null;
        Thread.ofVirtual().start(() -> {
            Past past = known;
            if (past == null) {
                Indicators after = new Indicators(asked);
                past = new Past(before, after.add(before), after);
            }
            Slice slice = Slice.around(Timeline.find(before, wanted.middle), wanted.count, before.size());
            Part done = new Part(past, slice, text(past.rows.subList(slice.from(), slice.to())));
            Platform.runLater(() -> {
                if (preparing == job) {
                    preparing = null;
                    part = done;
                    nextDraw = 0;
                }
            });
        });
    }

    /** @param shown null for an empty chart */
    private void draw(Part shown, List<ChartRow> today) {
        if (!setup.studies().equals(drawnStudies)) {
            call("setup", studies() + "," + macd);
            drawnStudies = setup.studies();
            drawnPart = null;
            drawnToday = List.of();
        }
        int same = 0;
        while (same < Math.min(today.size(), drawnToday.size()) && today.get(same).equals(drawnToday.get(same))) {
            same++;
        }
        boolean few = shown == drawnPart && today.size() - same <= FEW && today.size() >= drawnToday.size();
        boolean empty = (shown == null || shown.size() == 0) && today.isEmpty();
        if (few && !(jump && !empty)) {
            if (same < today.size()) {
                call("update", "[" + text(today.subList(same, today.size())) + "]");
            }
        } else {
            long price = empty ? Px.DOLLAR : (today.isEmpty() ? shown.past.rows.get(shown.slice.to() - 1) : today.getLast()).bar().close();
            call("show", "[" + (shown == null ? "" : shown.text) + text(today) + "]," + (setup.timeframe() != Timeframe.DAY) + ","
                    + (Px.tick(price) == 1 ? 4 : 2) + "," + jump + "," + (shown != null && !shown.isNewest()));
            // An empty chart is only a pause on the way to the next one.
            jump &= empty;
        }
        drawnPart = shown;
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
