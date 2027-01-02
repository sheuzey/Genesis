package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartRow;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawing;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Indicators;
import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.chart.Pivots;
import com.heuzey.genesis.chart.Slice;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.chart.Timeline;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.concurrent.Worker;
import javafx.event.EventHandler;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One chart, with its own timeframe, span and studies. TradingView's Lightweight Charts draws it in a web view, from chart.html
 * and chart.js, which load nothing from the internet. All numbers are worked out here, not there.
 */
final class ChartPane extends DockedPane {

    /** Drawing costs far more processor time than the ladder does. */
    private static final long DRAW_EVERY = 250_000_000L;
    /** How many candles to send at first, at least. */
    private static final int LEAST = 500;
    /** More changed candles than this are sent as a whole new chart. */
    private static final int FEW = 5;
    /** What the name of a pivot level begins with on the page. Its price follows. */
    private static final String PIVOT = "p";
    /** A page with a lasting problem must not be loaded over and over. */
    private static final long RESTART_EVERY = 10_000_000_000L;
    private static final URI TRADING_VIEW = URI.create("https://www.tradingview.com/");
    static final String PAGE = resource("chart.html").replace("/*LIBRARY*/", resource("lightweight-charts.js"))
            .replace("/*CHART*/", resource("chart.js"));

    private final WebView web = new WebView();
    private final WebEngine engine = web.getEngine();
    private final Label message = new Label();
    private final Drawings drawings;
    // For the levels that Genesis finds.
    private final Button generate = new Button("Generate levels");
    private final Button save = new Button();
    private final Button discard = new Button("Discard");
    private final ToggleGroup tools = new ToggleGroup();
    private final ColorPicker color = new ColorPicker();
    /** Whether lines are selected on the page. Then the page has the keyboard, as after every click on it. */
    private boolean picked;
    private final InvalidationListener onFocus = o -> keyboardMoved();
    private final EventHandler<MouseEvent> onPress = e -> {
        if (e.getTarget() != web) {
            unpick();
        }
    };
    /** When the page was last loaded again because of a problem, or null. */
    private Long restarted;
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
    private record Past(Timeframe timeframe, List<Bar> bars, long closeBefore, List<ChartRow> rows, Indicators after) {
    }

    /**
     * What the page gets of them, also as text.
     *
     * @param first the place of the first candle that the chart has at all
     */
    private record Part(Past past, int first, Slice slice, String text) {
        /** Whether today follows it. */
        boolean isNewest() {
            return slice.to() == past.rows.size();
        }

        int size() {
            return slice.to() - slice.from();
        }
    }

    /**
     * What the user looks at, in seconds since 1970.
     *
     * @param to {@link #NEWEST} if the newest candle is in view
     */
    private record View(long from, long to) {
        static final long NEWEST = Long.MAX_VALUE;
    }

    /** Null until it is worked out for the current setup. */
    private Part part;
    /** What the user looks at, or null for the newest candles until the page tells. */
    private View view;
    private boolean viewChanged;
    /** True while the user drags the bar below the chart to candles that the page does not have yet. */
    private boolean scrolling;
    /** What {@link #prepare} is busy with, or null. */
    private Object preparing;

    /**
     * The candles that the pivots are from: all days before today, and those of the chart before today, from the first of these
     * places on, and how many of today.
     */
    private record Seen(List<Bar> days, List<Bar> before, int first, int today) {
        /** Comparing thousands of candles would take too long, and they only change with the list. */
        boolean is(Seen other) {
            return other != null && days == other.days && before == other.before && first == other.first && today == other.today;
        }
    }

    /** Null until somebody looked for pivots. */
    private Seen seen;
    private Pivots pivots = Pivots.NONE;
    /** Prices of levels for the user to keep or not, by their number, or null. He can move them, and remove some of them. */
    private Map<Long, Long> offer;
    /** The number of the newest one. They are below 0, because those of {@link Drawings} are above it. */
    private long offers;
    private boolean levelsChanged;

    // What the page shows now.
    private List<Study> drawnStudies;
    private long drawnVersion = -1;
    /** Null if it is empty. */
    private Part drawnPart;
    private List<ChartRow> drawnToday = List.of();
    private String drawnMarks = "[]";
    private String drawnFills = "[]";
    /** How many candles of this chart are before and after those that the page has. */
    private String drawnRest = "";
    private long drawnDrawings = -1;
    private String drawnShapes = "";
    private String drawnLevels = "";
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
        header(controls());

        web.setContextMenuEnabled(false);
        // Typing belongs to the symbol and quantity boxes.
        web.setFocusTraversable(false);
        web.setMinSize(0, 0);
        // Its own preferred size would push the other views aside.
        web.setPrefSize(100, 100);
        // Until the page has drawn for the first time this is all there is to see, and it would be white.
        web.setPageFill(Color.web(Look.BACKGROUND));
        engine.setCreatePopupHandler(features -> null);
        engine.setOnAlert(e -> {
            if (e.getData().equals("tradingview")) {
                browser.accept(TRADING_VIEW);
            } else {
                onMessage(e.getData().split(" "));
            }
        });
        engine.getLoadWorker().stateProperty().addListener((o, before, now) -> {
            ready = now == Worker.State.SUCCEEDED && isOwnPage();
            if (now == Worker.State.SUCCEEDED && !ready) {
                restart("it showed another page");
            }
        });
        engine.loadContent(PAGE);
        // The Delete key belongs to the chart while lines are selected in it.
        web.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (!picked || !ready) {
                return;
            }
            if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) {
                call("removePicked", "");
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                call("unpick", "");
            }
        });
        sceneProperty().addListener((o, before, now) -> {
            if (before != null) {
                before.focusOwnerProperty().removeListener(onFocus);
                before.removeEventFilter(MouseEvent.MOUSE_PRESSED, onPress);
            }
            if (now != null) {
                now.focusOwnerProperty().addListener(onFocus);
                now.addEventFilter(MouseEvent.MOUSE_PRESSED, onPress);
            }
        });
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
        SpanMenu spans = new SpanMenu(setup, s -> choose(this.setup.with(s)));
        ToggleGroup group = new ToggleGroup();
        for (Timeframe t : Timeframe.values()) {
            ToggleButton b = new ToggleButton(t.label());
            Look.small(b);
            b.setToggleGroup(group);
            b.setSelected(t == setup.timeframe());
            b.setOnAction(e -> {
                // Clicking the chosen one must not switch it off.
                b.setSelected(true);
                choose(this.setup.with(t));
                spans.show(this.setup);
            });
            controls.add(b);
        }
        controls.add(spans);
        controls.add(new StudyMenu(setup, drawings, () -> candles == null ? null : candles.symbol(), s -> choose(this.setup.with(s)), this::vwapWidth));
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
        controls.addAll(List.of(generate, save, discard));
        Look.small(generate, save, discard);
        controls.subList(controls.size() - 3, controls.size()).forEach(b -> b.managedProperty().bind(b.visibleProperty()));
        generate.setTooltip(new Tooltip("""
                Find the prices where the stock stopped or turned: in all of its daily candles, and in the newest ones of this chart.
                They are dashed until you save them. Drag one to move it.
                Point at one for the × that removes it and the ✓ that saves only this one."""));
        generate.setOnAction(e -> {
            Map<Long, Long> found = new LinkedHashMap<>();
            pivots.without(drawings.levels(candles.symbol())).levels().forEach(l -> found.put(--offers, l.price()));
            offer(found);
        });
        save.setTooltip(new Tooltip("""
                Keep all dashed levels as price levels of your own, also those above and below what you see.
                They are on all charts of this stock and the ladder, also at the next launch."""));
        save.setOnAction(e -> {
            drawings.add(candles.symbol(), offer.values().stream().map(Drawing.Level::new).toArray(Drawing[]::new));
            offer(null);
        });
        discard.setTooltip(new Tooltip("Put the dashed levels away without saving them"));
        discard.setOnAction(e -> offer(null));
        offer(null);
        return controls.toArray(Node[]::new);
    }

    /** What the page tells: a word, and the numbers that belong to it. */
    private void onMessage(String[] words) {
        switch (words[0]) {
            case "volume" -> volume = Double.parseDouble(words[1]);
            case "macd" -> macd = Double.parseDouble(words[1]);
            case "view" -> look(Double.parseDouble(words[1]), Double.parseDouble(words[2]));
            case "scroll" -> {
                look(Double.parseDouble(words[1]), Double.parseDouble(words[2]));
                scrolling = true;
                nextDraw = 0;
            }
            case "drawn" -> {
                finished = true;
                tools.selectToggle(null);
                finished = false;
            }
            case "drawing" -> change(words);
            case "picked" -> {
                picked = Integer.parseInt(words[1]) > 0;
                if (picked) {
                    web.requestFocus();
                }
            }
            default -> {
            }
        }
    }

    /** Only one chart has selected lines, and none while the user types or works elsewhere. A click in the ladder leaves the keyboard here. */
    private void keyboardMoved() {
        if (getScene() != null && getScene().getFocusOwner() != web) {
            unpick();
        }
    }

    private void unpick() {
        if (picked && ready) {
            call("unpick", "");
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
        return new ChartSetup(setup.timeframe(), setup.spans(), setup.studies(), setup.vwapWidth(), volume, macd);
    }

    /** @param newCandles null to show nothing */
    void show(Candles newCandles) {
        if (candles == null || newCandles == null || !candles.symbol().equals(newCandles.symbol())) {
            offer(null);
        }
        candles = newCandles;
        showNewest();
    }

    private void choose(ChartSetup chosen) {
        boolean other = chosen.timeframe() != setup.timeframe() || chosen.span() != setup.span();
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
        seen = null;
        pivots = Pivots.NONE;
        buttons();
        jump = true;
        view = null;
        scrolling = false;
        redraw();
    }

    /**
     * The page tells what the user looks at now.
     *
     * @param from the left edge, as a place among the candles that the page has. It can be before the first one
     * @param to   the right edge
     */
    private void look(double from, double to) {
        if (drawnPart == null || jump) {
            return;
        }
        Timeline all = timeline();
        int before = drawnPart.slice.from();
        boolean newest = drawnPart.isNewest() && to >= drawnPart.size() + drawnToday.size() - 1;
        view = new View(all.time(before + from), newest ? View.NEWEST : all.time(before + to));
        viewChanged = true;
    }

    /** The candles that this chart needs, and how far back. */
    Map.Entry<Timeframe, Span> wanted() {
        return Map.entry(setup.timeframe(), setup.span());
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
     * @param fills what the user bought and sold, as JSON
     * @return false if it had nothing to do
     */
    boolean frame(long now, String marks, String fills) {
        if (!ready || now < nextDraw) {
            return false;
        }
        try {
            return draw(now, marks, fills);
        } catch (RuntimeException e) {
            // Such as an error on the page. It would halt all windows, the ladders too, again with each frame.
            e.printStackTrace();
            restart("it could not be drawn");
            return true;
        }
    }

    private boolean draw(long now, String marks, String fills) {
        // Read the version first: a change that lands during this frame is then drawn in the next one.
        long version = candles == null ? 0 : candles.version();
        boolean marksChanged = !marks.equals(drawnMarks);
        boolean fillsChanged = !fills.equals(drawnFills);
        boolean shapesChanged = drawings.version() != drawnDrawings;
        if (version == drawnVersion && !viewChanged && !marksChanged && !fillsChanged && !shapesChanged && !levelsChanged) {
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
        if (fillsChanged && drawnStudies != null) {
            drawnFills = fills;
            call("fill", fills);
        }
        if (shapesChanged) {
            // It can come from another chart.
            color.setValue(Color.web(drawings.color()));
        }
        if (drawnPart != null) {
            drawnDrawings = drawings.version();
            shapes();
            levels();
        }
        levelsChanged = false;
        return true;
    }

    // The levels that Genesis finds

    /**
     * Looks for them again whenever a candle is over, on another thread. They go back as far as the stock does, however far back
     * the chart goes: in candles of a day, and in those of the chart for as long as is usual for its timeframe.
     */
    private void find(List<Bar> before, List<Bar> now) {
        Timeframe timeframe = setup.timeframe();
        List<Bar> days = candles.past(Timeframe.DAY);
        int first = Timeline.find(before, timeframe.start(candles.first(timeframe, Span.usual(timeframe))));
        Seen these = new Seen(days, before, first, now.size());
        if (these.is(seen)) {
            return;
        }
        seen = these;
        Thread.ofVirtual().start(() -> {
            Pivots all = days == null ? Pivots.NONE : Pivots.ofDays(days);
            if (timeframe.isIntraday()) {
                List<Bar> over = new ArrayList<>(before.subList(first, before.size()));
                over.addAll(now.subList(0, Math.max(0, now.size() - 1)));
                all = Pivots.join(List.of(all, Pivots.of(timeframe, over)));
            }
            Pivots found = all;
            Platform.runLater(() -> {
                if (seen == these) {
                    pivots = found;
                    levelsChanged = true;
                    buttons();
                }
            });
        });
    }

    /** @param levels to show until the user saves them or puts them away, or null for none */
    private void offer(Map<Long, Long> levels) {
        offer = levels;
        levelsChanged = true;
        nextDraw = 0;
        buttons();
    }

    private void buttons() {
        generate.setVisible(offer == null);
        generate.setDisable(pivots.levels().isEmpty());
        save.setVisible(offer != null);
        discard.setVisible(offer != null);
        if (offer != null) {
            save.setText(offer.isEmpty() ? "No new levels" : offer.size() == 1 ? "Save 1 level" : "Save " + offer.size() + " levels");
            save.setDisable(offer.isEmpty());
        }
    }

    /** What the study shows, as far as nothing else marks it, or nothing without the study. The ladder shows them too. */
    Pivots study() {
        if (candles == null || !setup.studies().contains(Study.PIVOTS)) {
            return Pivots.NONE;
        }
        List<Long> marked = new ArrayList<>(drawings.levels(candles.symbol()));
        marked.addAll(drawings.hiddenPivots(candles.symbol()));
        if (drawings.showsKeyLevels()) {
            candles.levels().all().stream().map(KeyLevels.Level::price).forEach(marked::add);
        }
        return pivots.without(marked);
    }

    /** Shows those of the study, or none while the user can save some: those are {@link #shapes}. */
    private void levels() {
        ArrayNode all = Json.MAPPER.createArrayNode();
        if (offer == null) {
            study().levels().forEach(l -> all.add((double) l.price() / Px.DOLLAR));
        }
        // The highest and the lowest price in view are key levels too. Only the page knows them while the user moves the chart.
        String text = all + ",'" + StudyMenu.color(Study.PIVOTS) + "'," + (drawings.showsKeyLevels() ? "'" + Look.KEY_LEVEL + "'" : "null") + "," + pivots.beside();
        if (!text.equals(drawnLevels)) {
            drawnLevels = text;
            call("levels", text);
        }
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
        if (offer != null) {
            offer.forEach((number, price) -> shapes.addObject().put("id", number).put("price", (double) price / Px.DOLLAR).put("offered", true));
        }
        String text = shapes + ", '" + drawings.color() + "'";
        if (!text.equals(drawnShapes)) {
            drawnShapes = text;
            call("shapes", text);
        }
    }

    private Timeline timeline() {
        return new Timeline(drawnPart.past.timeframe, drawnPart.past.bars, today);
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
        nextDraw = 0;
        if (words[1].equals("remove")) {
            remove(symbol, List.of(words).subList(2, words.length));
            return;
        }
        if (words[2].startsWith(PIVOT)) {
            long pivot = price(words[2].substring(PIVOT.length()));
            if (words[1].equals("keep")) {
                drawings.add(symbol, new Drawing.Level(pivot));
            } else {
                drawings.movePivot(symbol, pivot, price(words[3]));
            }
            return;
        }
        long number = words[1].equals("add") ? 0 : Long.parseLong(words[2]);
        if (number < 0) {
            changeOffer(words, number);
            return;
        }
        Drawing old = drawings.of(symbol).get(number);
        switch (words[1]) {
            case "add" -> drawings.add(symbol, words.length == 3 ? new Drawing.Level(price(words[2])) : new Drawing.Line(point(words, 2), point(words, 4)));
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
    }

    /** @param all numbers of drawings and of offered levels, and the prices of pivot levels */
    private void remove(String symbol, List<String> all) {
        List<Long> pivots = all.stream().filter(w -> w.startsWith(PIVOT)).map(w -> price(w.substring(PIVOT.length()))).toList();
        List<Long> numbers = all.stream().filter(w -> !w.startsWith(PIVOT)).map(Long::valueOf).toList();
        drawings.remove(symbol, numbers, pivots);
        if (offer != null && offer.keySet().removeAll(Set.copyOf(numbers))) {
            offer(offer.isEmpty() ? null : offer);
        }
    }

    /** The same for a level that is not saved yet. */
    private void changeOffer(String[] words, long number) {
        if (offer == null || !offer.containsKey(number)) {
            return;
        }
        switch (words[1]) {
            case "level" -> offer.put(number, price(words[3]));
            case "keep" -> drawings.add(candles.symbol(), new Drawing.Level(offer.remove(number)));
            default -> throw new IllegalArgumentException(words[1]);
        }
        offer(offer.isEmpty() ? null : offer);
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
        Timeframe timeframe = setup.timeframe();
        String why = candles.message(timeframe);
        message.setText(why != null ? why : drawings.problem() != null ? drawings.problem() : "");
        List<Bar> before = candles.past(timeframe);
        if (before == null) {
            draw(null, List.of());
            return true;
        }
        // The page would lose its place if its candles changed during a drag. The bar below it waits for them.
        boolean held = part != null && drawnPart != null && web.isPressed() && !scrolling;
        int first = Timeline.find(before, timeframe.start(candles.first(timeframe, setup.span())));
        List<Bar> now = candles.today(timeframe);
        Timeline all = new Timeline(timeframe, before, now);
        double to = view == null || view.to == View.NEWEST ? all.count() : all.place(view.to);
        // A chart begins with one candle for each pixel.
        double from = view == null ? to - Math.max(LEAST, web.getWidth()) : all.place(view.from);
        int count = (int) Math.ceil(to - from);
        int middle = (int) Math.clamp(to - count / 2.0, first, before.size());
        // Without candles from the day before, the halt bands have to be told where that ended.
        long closeBefore = timeframe == Timeframe.S10 ? candles.levels().closeBefore() : 0;
        boolean enough = part != null && part.past.bars == before && part.past.closeBefore == closeBefore && part.slice.covers(middle, count, first, before.size());
        if (!enough && !held && (part == null || part == drawnPart)) {
            prepare(before, closeBefore, first, middle, count);
            return false;
        }
        Part shown = held ? drawnPart : part;
        today = now;
        find(shown.past.bars, now);
        boolean replaced = draw(shown, shown.isNewest() ? shown.past.after.copy().add(today, candles.limits()) : List.of());
        if (enough && !held) {
            String rest = rest(part);
            if (scrolling && !replaced || !rest.equals(drawnRest)) {
                drawnRest = rest;
                call("extent", rest);
            }
            scrolling = false;
        }
        // Nobody has to know while the edge is out of sight.
        String waiting = why != null || from > first + 1 ? null : candles.olderMessage(timeframe);
        older.setText(waiting == null ? "" : waiting);
        return enough && !held;
    }

    /** How many candles of this chart are before and after these, for the page. */
    private String rest(Part shown) {
        return shown.slice.from() - shown.first + "," + (shown.isNewest() ? 0 : shown.past.rows.size() - shown.slice.to() + today.size());
    }

    /**
     * Works out thousands of candles on another thread, because the ladder cannot draw while this one is busy.
     *
     * @param closeBefore the price at the end of the day before these candles, or 0 if they say so themselves
     * @param first       the place of the first candle that the chart has
     * @param middle      the candle in the middle of the view
     * @param count       how many fit into it
     */
    private void prepare(List<Bar> before, long closeBefore, int first, int middle, int count) {
        if (preparing != null) {
            return;
        }
        Object job = new Object();
        preparing = job;
        ChartSetup asked = setup;
        Past known = part != null && part.past.bars == before && part.past.closeBefore == closeBefore ? part.past : null;
        boolean wholeDay = candles.hasWholeDay(setup.timeframe());
        Thread.ofVirtual().start(() -> {
            Past past = known;
            if (past == null) {
                Indicators after = new Indicators(asked, wholeDay);
                after.closeBefore(closeBefore);
                past = new Past(asked.timeframe(), before, closeBefore, after.add(before), after);
            }
            Slice slice = Slice.around(middle, count, first, before.size());
            Part done = new Part(past, first, slice, text(past.timeframe, past.rows.subList(slice.from(), slice.to())));
            Platform.runLater(() -> {
                if (preparing == job) {
                    preparing = null;
                    part = done;
                    nextDraw = 0;
                }
            });
        });
    }

    /**
     * @param shown null for an empty chart
     * @return whether all candles on the page were replaced, and not only the newest
     */
    private boolean draw(Part shown, List<ChartRow> today) {
        if (!setup.studies().equals(drawnStudies)) {
            call("setup", studies() + ",{volume:" + volume + ",macd:" + macd + "}");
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
        boolean replaces = !few || jump && !empty;
        if (!replaces) {
            if (same < today.size()) {
                call("update", "[" + text(shown.past.timeframe, today.subList(same, today.size())) + "]");
            }
        } else {
            long price = empty ? Px.DOLLAR : (today.isEmpty() ? shown.past.rows.get(shown.slice.to() - 1) : today.getLast()).bar().close();
            Timeframe these = shown == null ? setup.timeframe() : shown.past.timeframe;
            drawnRest = shown == null ? "0,0" : rest(shown);
            call("show", "[" + (shown == null ? "" : shown.text) + text(these, today) + "]," + these.isIntraday() + "," + (Px.tick(price) == 1 ? 4 : 2) + "," + jump + "," + drawnRest + "," + (these == Timeframe.S10));
            // An empty chart is only a pause on the way to the next one.
            jump &= empty;
        }
        drawnPart = shown;
        drawnToday = today;
        return replaces;
    }

    private void call(String function, String arguments) {
        engine.executeScript(function + "(" + arguments + ")");
    }

    private boolean isOwnPage() {
        return engine.executeScript("typeof candleScale").equals("function");
    }

    /** Loads the page again and draws everything, because nothing else brings a chart back. */
    private void restart(String why) {
        ready = false;
        long now = System.nanoTime();
        if (restarted != null && now - restarted < RESTART_EVERY) {
            message.setText("This chart has a problem. Close it and add another one.");
            return;
        }
        restarted = now;
        System.err.println("A chart starts again: " + why);
        picked = false;
        drawnStudies = null;
        drawnPart = null;
        drawnToday = List.of();
        drawnMarks = "[]";
        drawnFills = "[]";
        drawnRest = "";
        drawnDrawings = -1;
        drawnShapes = "";
        drawnLevels = "";
        showNewest();
        // Not from within the page's own loading.
        Platform.runLater(() -> engine.loadContent(PAGE));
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

    private static String text(Timeframe timeframe, List<ChartRow> rows) {
        StringBuilder all = new StringBuilder();
        rows.forEach(r -> write(timeframe, r, all));
        return all.toString();
    }

    /** New York time as if it were UTC, because the library only shows that. */
    static long shownTime(long time) {
        return time + FeedInfo.MARKET.getRules().getOffset(Instant.ofEpochSecond(time)).getTotalSeconds();
    }

    private static void write(Timeframe timeframe, ChartRow r, StringBuilder to) {
        Bar b = r.bar();
        to.append('[').append(shownTime(b.time()));
        for (long price : new long[]{b.open(), b.high(), b.low(), b.close()}) {
            to.append(',').append((double) price / Px.DOLLAR);
        }
        Timeframe.Regular regular = timeframe.regular(b.time());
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
