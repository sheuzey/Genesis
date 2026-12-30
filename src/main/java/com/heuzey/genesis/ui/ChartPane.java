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
import com.heuzey.genesis.chart.Zoom;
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
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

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
    /** Their parts of the height. The user drags them on the page, which then tells. */
    private double volume;
    private double macd;
    /** Null without a symbol. */
    private Candles candles;

    /** All known candles before today with their studies. They only change when more are read, so this is worked out once. */
    private record Past(Timeframe size, List<Bar> bars, List<ChartRow> rows, Indicators after) {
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

    /** How many candles are in view until the page tells, at most. */
    private static final int AT_FIRST = 200;

    /** What the candles now show: those that the user picked, or larger ones while the chart is zoomed out. */
    private Timeframe size;
    /** The larger or smaller ones that come next, once they are read. Otherwise the same. */
    private Timeframe next;
    /** Null until it is worked out for the current setup. */
    private Part part;
    /** What the user looks at, or null for the newest candles until the page tells. */
    private Zoom.View view;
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
    /** How many candles there are in all if the page has the first and the last one, or 0. */
    private int drawnWhole;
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
        volume = setup.volume();
        macd = setup.macd();
        size = setup.timeframe();
        next = size;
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
        for (Timeframe t : Timeframe.CHOICES) {
            ToggleButton b = new ToggleButton(t.label());
            Look.small(b);
            b.setToggleGroup(group);
            b.setSelected(t == setup.timeframe());
            b.setOnAction(e -> {
                // Clicking the chosen one must not switch it off.
                b.setSelected(true);
                choose(this.setup.with(t));
            });
            controls.add(b);
        }
        controls.add(new StudyMenu(setup, s -> choose(this.setup.with(s)), this::vwapWidth));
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
            case "volume" -> volume = Double.parseDouble(words[1]);
            case "macd" -> macd = Double.parseDouble(words[1]);
            case "view" -> look(Double.parseDouble(words[1]), Double.parseDouble(words[2]), Integer.parseInt(words[3]));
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
        return new ChartSetup(setup.timeframe(), setup.studies(), setup.vwapWidth(), volume, macd);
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

    /** Only the line changes, so nothing has to be worked out or drawn from the start. */
    private void vwapWidth(int pixels) {
        setup = setup.withVwapWidth(pixels);
        if (ready && drawnStudies != null) {
            call("thickness", "'" + Study.Kind.VWAP + "'," + pixels);
        }
    }

    private void showNewest() {
        jump = true;
        view = null;
        size = setup.timeframe();
        next = size;
        redraw();
    }

    /**
     * The page tells what the user looks at now.
     *
     * @param from  the left edge, as a place among the candles that the page has. It can be before the first one
     * @param to    the right edge
     * @param width in pixels
     */
    private void look(double from, double to, int width) {
        if (drawnPart == null || jump || width <= 0) {
            return;
        }
        Timeline all = timeline();
        int first = drawnPart.slice.from();
        int end = drawnPart.size() + drawnToday.size();
        if (drawnPart.isNewest() && to >= end - 1) {
            // Without the empty part after the newest candle, or the candles would get too small to fill the rest.
            int filled = (int) Math.round(width * Math.clamp((end - from) / (to - from), 0, 1));
            view = new Zoom.View(all.time(first + from), Zoom.View.NEWEST, Math.max(1, filled));
        } else {
            view = new Zoom.View(all.time(first + from), all.time(first + to), width);
        }
        viewChanged = true;
    }

    /** The candles that this chart needs, now or next. */
    Set<Timeframe> wanted() {
        return EnumSet.of(setup.timeframe(), size, next);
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
        return new Timeline(drawnPart.past.size, drawnPart.past.bars, today);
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
        // The page would lose its place if its candles changed during a drag.
        boolean held = part != null && drawnPart != null && web.isPressed();
        Map<Timeframe, Zoom.Known> looked = new EnumMap<>(Timeframe.class);
        Function<Timeframe, Zoom.Known> known = t -> looked.computeIfAbsent(t, k -> candles.known(k, view));
        if (view != null && !held) {
            zoom(known);
        }
        List<Bar> before = candles.past(size);
        if (before == null) {
            draw(null, List.of());
            return true;
        }
        List<Bar> now = candles.today(size);
        Timeline all = new Timeline(size, before, now);
        double to = view == null || view.to() == Zoom.View.NEWEST ? all.count() : all.place(view.to());
        double from = view == null ? to - AT_FIRST : all.place(view.from());
        // Too many only fit while larger candles are on their way. Until then the newest of them are enough.
        int count = (int) Math.ceil(Math.min(to - from, Math.max(AT_FIRST, view == null ? 0 : view.width())));
        int middle = (int) Math.clamp(to - count / 2.0, 0, before.size());
        boolean enough = part != null && part.past.size == size && part.past.bars == before && part.slice.covers(middle, count, before.size());
        if (!enough && !held && (part == null || part == drawnPart)) {
            prepare(before, middle, count);
            return false;
        }
        Part shown = held ? drawnPart : part;
        today = shown.past.size == size ? now : candles.today(shown.past.size);
        draw(shown, shown.isNewest() ? shown.past.after.copy().add(today, candles.limits()) : List.of());
        if (Slice.isNearStart(middle, count)) {
            candles.wantOlder(size);
        }
        if (enough && !held) {
            int whole = view != null && part.isNewest() && part.slice.from() == 0 && Zoom.isWhole(size, known) ? all.count() : 0;
            if (whole != drawnWhole) {
                drawnWhole = whole;
                call("limit", String.valueOf(whole));
            }
        }
        // Nobody has to know while the edge is out of sight.
        String waiting = from > 0 ? null : candles.olderMessage(candles.past(next) == null ? next : size);
        older.setText(waiting == null || why != null ? "" : waiting);
        return enough && !held;
    }

    /** Goes on to larger or smaller candles, and asks for better ones if they are not read as far as the user looks. */
    private void zoom(Function<Timeframe, Zoom.Known> known) {
        next = Zoom.pick(setup.timeframe(), size, view, false, known);
        size = Zoom.pick(setup.timeframe(), size, view, true, known);
        if (next != size) {
            candles.wantOlder(next);
        }
    }

    /**
     * Works out thousands of candles on another thread, because the ladder cannot draw while this one is busy.
     *
     * @param middle the candle in the middle of the view
     * @param count  how many fit into it
     */
    private void prepare(List<Bar> before, int middle, int count) {
        if (preparing != null) {
            return;
        }
        Object job = new Object();
        preparing = job;
        ChartSetup asked = new ChartSetup(size, setup.studies());
        Past known = part != null && part.past.size == size && part.past.bars == before ? part.past : null;
        Thread.ofVirtual().start(() -> {
            Past past = known;
            if (past == null) {
                Indicators after = new Indicators(asked);
                past = new Past(asked.timeframe(), before, after.add(before), after);
            }
            Slice slice = Slice.around(middle, count, before.size());
            Part done = new Part(past, slice, text(past.size, past.rows.subList(slice.from(), slice.to())));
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
            call("setup", studies() + ",{volume:" + volume + ",macd:" + macd + "}");
            drawnStudies = setup.studies();
            drawnPart = null;
            drawnToday = List.of();
            drawnWhole = 0;
        }
        int same = 0;
        while (same < Math.min(today.size(), drawnToday.size()) && today.get(same).equals(drawnToday.get(same))) {
            same++;
        }
        boolean few = shown == drawnPart && today.size() - same <= FEW && today.size() >= drawnToday.size();
        boolean empty = (shown == null || shown.size() == 0) && today.isEmpty();
        if (few && !(jump && !empty)) {
            if (same < today.size()) {
                call("update", "[" + text(shown.past.size, today.subList(same, today.size())) + "]");
            }
        } else {
            long price = empty ? Px.DOLLAR : (today.isEmpty() ? shown.past.rows.get(shown.slice.to() - 1) : today.getLast()).bar().close();
            Timeframe these = shown == null ? setup.timeframe() : shown.past.size;
            call("show", "[" + (shown == null ? "" : shown.text) + text(these, today) + "],'" + (these == setup.timeframe() ? "" : these.words()) + "',"
                    + these.isIntraday() + "," + (Px.tick(price) == 1 ? 4 : 2) + "," + jump + "," + (shown != null && !shown.isNewest()));
            if (jump || drawnPart == null || drawnPart.past.size != these) {
                drawnWhole = 0;
            }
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
        int column = 8;
        for (Study s : setup.studies()) {
            ObjectNode one = all.addObject().put("kind", s.kind().name()).put("name", s.label()).put("color", StudyMenu.color(s)).put("column", column);
            if (s.kind() == Study.Kind.VWAP) {
                one.put("width", setup.vwapWidth());
            }
            column += s.values();
        }
        return all.toString();
    }

    private static String text(Timeframe size, List<ChartRow> rows) {
        StringBuilder all = new StringBuilder();
        rows.forEach(r -> write(size, r, all));
        return all.toString();
    }

    private static void write(Timeframe size, ChartRow r, StringBuilder to) {
        Bar b = r.bar();
        to.append('[').append(b.time() + FeedInfo.MARKET.getRules().getOffset(Instant.ofEpochSecond(b.time())).getTotalSeconds());
        for (long price : new long[]{b.open(), b.high(), b.low(), b.close()}) {
            to.append(',').append((double) price / Px.DOLLAR);
        }
        Timeframe.Regular regular = size.regular(b.time());
        to.append(',').append(b.volume()).append(',').append(regular.from()).append(',').append(regular.to());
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
