package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.Dock.Side;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.OrderManager;
import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import tools.jackson.databind.node.ArrayNode;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The charts of a window, all for its symbol. Dragging one by its header puts it at any side of another one or along a
 * whole edge. Dropped in the middle of another one, the two change places.
 */
final class ChartArea extends StackPane {

    static final double MIN_WIDTH = 320;
    /** This close to an edge of the whole area, a chart goes along all of it. */
    private static final double EDGE = 24;
    private static final double DRAG_AFTER = 6;
    private static final long TICK_EVERY = 250_000_000L;
    /** For how many frames the dividers are put back where they belong. They move while the charts get their sizes. */
    private static final int SETTLING = 20;

    /**
     * Where a dragged chart would go.
     *
     * @param beside null for the edge of the whole area
     * @param side   null to change places
     */
    private record Drop(ChartPane beside, Side side, Bounds place) {
    }

    private final DepthFeed feed;
    private final PriceHistory history;
    private final Supplier<OrderManager> orders;
    private final Consumer<URI> browser;
    private final Consumer<ChartPane> onExpand;
    private final Runnable onEmpty;
    private final Region highlight = new Region();

    /** Null without a chart. Its sizes are those from before the user last moved a divider: see {@link #now}. */
    private Dock<ChartPane> dock;
    private final Map<SplitPane, double[]> dividers = new HashMap<>();
    private int settling;
    /** The chart that fills the window, outside this area, or null. */
    private ChartPane expanded;
    /** Stands in for it here, so the others keep their sizes. */
    private final Region gap = new Region();

    private String symbol;
    /** Null without a symbol or without a chart. */
    private Candles candles;
    private long nextTick;
    /** Whose turn it is to draw. */
    private int turn;

    private OrderManager markedOrders;
    private long markedVersion;
    private String marks = "[]";

    private Point2D pressed;
    private Drop drop;

    /**
     * @param onExpand shows this chart in front of everything, or null for none
     * @param onEmpty  runs when the last chart was closed
     */
    ChartArea(DepthFeed feed, PriceHistory history, Supplier<OrderManager> orders, Consumer<URI> browser, Consumer<ChartPane> onExpand,
              Runnable onEmpty) {
        this.feed = feed;
        this.history = history;
        this.orders = orders;
        this.browser = browser;
        this.onExpand = onExpand;
        this.onEmpty = onEmpty;
        setMinWidth(MIN_WIDTH);
        highlight.setStyle("-fx-background-color: rgba(56, 139, 253, 0.25); -fx-border-color: #388bfd; -fx-border-width: 2;");
        highlight.setManaged(false);
        highlight.setMouseTransparent(true);
        highlight.setVisible(false);
    }

    // Which charts there are

    boolean isEmpty() {
        return dock == null;
    }

    /** What to save, or null without a chart. */
    Dock<ChartSetup> setups() {
        return dock == null ? null : now().map(ChartPane::setup);
    }

    void open(Dock<ChartSetup> layout) {
        place(layout.map(this::chart));
        follow();
    }

    /** Opens one more chart, in half of the space of the largest one. */
    void add() {
        if (dock == null) {
            open(new Dock.Leaf<>(ChartSetup.DEFAULT));
            return;
        }
        expand(null);
        List<Timeframe> shown = timeframes();
        Timeframe next = Arrays.stream(Timeframe.values()).filter(t -> !shown.contains(t)).findFirst().orElse(Timeframe.M1);
        ChartPane largest = dock.items().stream().max(Comparator.comparing(c -> c.getWidth() * c.getHeight())).orElseThrow();
        ChartPane added = chart(new ChartSetup(next, Study.DEFAULT));
        added.show(candles);
        place(now().with(added, largest, largest.getWidth() > 1.4 * largest.getHeight() ? Side.RIGHT : Side.BOTTOM));
    }

    private ChartPane chart(ChartSetup setup) {
        ChartPane c = new ChartPane(setup, p -> expand(p == expanded ? null : p), this::remove, browser);
        c.header().setOnMousePressed(e -> pressed = new Point2D(e.getSceneX(), e.getSceneY()));
        c.header().setOnMouseDragged(e -> drag(c, e));
        c.header().setOnMouseReleased(e -> release(c));
        return c;
    }

    private void remove(ChartPane c) {
        if (c == expanded) {
            expand(null);
        }
        Dock<ChartPane> rest = now().without(c);
        c.close();
        place(rest);
        if (rest == null) {
            follow();
            onEmpty.run();
        }
    }

    /** Fills the window with one chart, or puts it back where it was. */
    private void expand(ChartPane c) {
        if (c == expanded) {
            return;
        }
        Dock<ChartPane> layout = now();
        expanded = c;
        place(layout);
        layout.items().forEach(p -> {
            p.expanded(p == c);
            p.header().setCursor(c == null ? Cursor.OPEN_HAND : Cursor.DEFAULT);
        });
        onExpand.accept(c);
    }

    /** Which chart fills the window, counted as in {@link Dock#items}, or -1. */
    int expanded() {
        return expanded == null ? -1 : dock.items().indexOf(expanded);
    }

    /** @param index as {@link #expanded()} gives it */
    void expand(int index) {
        expand(dock != null && index >= 0 && index < dock.items().size() ? dock.items().get(index) : null);
    }

    /** For when the window closes. */
    void close() {
        if (dock != null) {
            dock.items().forEach(ChartPane::close);
        }
        symbol = null;
        follow();
    }

    private List<Timeframe> timeframes() {
        return dock.items().stream().map(c -> c.setup().timeframe()).distinct().toList();
    }

    // The layout

    private void place(Dock<ChartPane> next) {
        // A view can only be in one place, so the old split panes must let go of theirs first.
        dividers.keySet().forEach(s -> s.getItems().clear());
        dividers.clear();
        dock = next;
        getChildren().clear();
        if (next != null) {
            getChildren().addAll(build(next), highlight);
        }
        settling = SETTLING;
    }

    private Node build(Dock<ChartPane> d) {
        return switch (d) {
            case Dock.Leaf<ChartPane> leaf -> leaf.item() == expanded ? gap : leaf.item();
            case Dock.Split<ChartPane> split -> {
                SplitPane pane = new SplitPane();
                pane.setOrientation(split.stacked() ? Orientation.VERTICAL : Orientation.HORIZONTAL);
                pane.setMinSize(0, 0);
                double[] at = new double[split.parts().size() - 1];
                double sum = 0;
                for (int i = 0; i < split.parts().size(); i++) {
                    pane.getItems().add(build(split.parts().get(i).dock()));
                    sum += split.parts().get(i).share();
                    if (i < at.length) {
                        at[i] = sum;
                    }
                }
                pane.setDividerPositions(at);
                dividers.put(pane, at);
                yield pane;
            }
        };
    }

    /** The layout with the sizes that the user gave the charts. */
    private Dock<ChartPane> now() {
        if (dock != null && settling == 0) {
            dock = read(getChildren().getFirst());
        }
        return dock;
    }

    private Dock<ChartPane> read(Node node) {
        if (!(node instanceof SplitPane pane)) {
            return new Dock.Leaf<>(node == gap ? expanded : (ChartPane) node);
        }
        double[] at = pane.getDividerPositions();
        List<Dock.Part<ChartPane>> parts = new ArrayList<>();
        for (int i = 0; i <= at.length; i++) {
            parts.add(new Dock.Part<>((i < at.length ? at[i] : 1) - (i > 0 ? at[i - 1] : 0), read(pane.getItems().get(i))));
        }
        return Dock.split(pane.getOrientation() == Orientation.VERTICAL, parts);
    }

    // Moving a chart

    private void drag(ChartPane moved, MouseEvent e) {
        if (expanded != null || pressed == null || drop == null && pressed.distance(e.getSceneX(), e.getSceneY()) < DRAG_AFTER) {
            return;
        }
        moved.header().setCursor(Cursor.CLOSED_HAND);
        drop = dropAt(moved, sceneToLocal(e.getSceneX(), e.getSceneY()));
        highlight.setVisible(drop != null);
        if (drop != null) {
            highlight.resizeRelocate(drop.place.getMinX(), drop.place.getMinY(), drop.place.getWidth(), drop.place.getHeight());
        }
    }

    private void release(ChartPane moved) {
        Drop chosen = drop;
        drop = null;
        pressed = null;
        highlight.setVisible(false);
        moved.header().setCursor(Cursor.OPEN_HAND);
        if (chosen == null) {
            return;
        }
        if (chosen.side == null) {
            place(now().swap(moved, chosen.beside));
        } else {
            Dock<ChartPane> others = now().without(moved);
            place(chosen.beside == null ? others.with(moved, chosen.side) : others.with(moved, chosen.beside, chosen.side));
        }
    }

    private Drop dropAt(ChartPane moved, Point2D p) {
        Bounds all = getLayoutBounds();
        if (dock.items().size() < 2 || !all.contains(p)) {
            return null;
        }
        Side edge = nearest(all, p);
        if (distance(all, p, edge) < EDGE) {
            return new Drop(null, edge, part(all, edge, 1.0 / 3));
        }
        for (ChartPane c : dock.items()) {
            Bounds b = sceneToLocal(c.localToScene(c.getLayoutBounds()));
            if (c != moved && b.contains(p)) {
                Side side = nearest(b, p);
                double size = side == Side.LEFT || side == Side.RIGHT ? b.getWidth() : b.getHeight();
                return distance(b, p, side) < 0.3 * size ? new Drop(c, side, part(b, side, 0.5)) : new Drop(c, null, b);
            }
        }
        return null;
    }

    private static double distance(Bounds b, Point2D p, Side side) {
        return switch (side) {
            case LEFT -> p.getX() - b.getMinX();
            case RIGHT -> b.getMaxX() - p.getX();
            case TOP -> p.getY() - b.getMinY();
            case BOTTOM -> b.getMaxY() - p.getY();
        };
    }

    /** Compares by the part of the width or height, so that a wide chart has room for all four. */
    private static Side nearest(Bounds b, Point2D p) {
        return Arrays.stream(Side.values()).min(Comparator.comparing(s ->
                distance(b, p, s) / (s == Side.LEFT || s == Side.RIGHT ? b.getWidth() : b.getHeight()))).orElseThrow();
    }

    private static Bounds part(Bounds b, Side side, double share) {
        double w = side == Side.LEFT || side == Side.RIGHT ? b.getWidth() * share : b.getWidth();
        double h = side == Side.TOP || side == Side.BOTTOM ? b.getHeight() * share : b.getHeight();
        return new BoundingBox(side == Side.RIGHT ? b.getMaxX() - w : b.getMinX(), side == Side.BOTTOM ? b.getMaxY() - h : b.getMinY(), w, h);
    }

    // What the charts show

    /** @param newSymbol null to show nothing */
    void load(String newSymbol) {
        symbol = newSymbol;
        follow();
    }

    private void follow() {
        Candles old = candles;
        candles = null;
        if (symbol != null && dock != null) {
            candles = new Candles(symbol, history);
            feed.subscribe(symbol, candles);
        }
        if (old != null) {
            feed.unsubscribe(old);
        }
        if (dock != null) {
            dock.items().forEach(c -> c.show(candles));
        }
    }

    /** Runs once per screen refresh. */
    void frame(long now) {
        if (dock == null) {
            return;
        }
        if (settling > 0) {
            settling--;
            dividers.forEach(SplitPane::setDividerPositions);
        }
        if (now >= nextTick) {
            nextTick = now + TICK_EVERY;
            if (candles != null) {
                candles.tick(timeframes());
            }
            marks = marks();
        }
        // One chart per frame at most, because the ladder waits for it.
        List<ChartPane> charts = expanded == null ? dock.items() : List.of(expanded);
        for (int i = 0; i < charts.size(); i++) {
            ChartPane c = charts.get((turn + i) % charts.size());
            if (c.frame(now, marks)) {
                turn += i + 1;
                return;
            }
        }
    }

    /** The average price and the open orders, as on the ladder. */
    private String marks() {
        OrderManager m = orders.get();
        if (m == markedOrders && m.version() == markedVersion) {
            return marks;
        }
        markedOrders = m;
        markedVersion = m.version();
        ArrayNode all = Json.MAPPER.createArrayNode();
        AccountFeed.Snapshot account = m.account();
        if (account != null && account.position().shares().signum() != 0) {
            all.addArray().add(account.position().averagePrice()).add(Look.AMBER).add("AVG " + plain(account.position().shares()));
        }
        for (AccountFeed.Order o : m.working()) {
            if (o.price() > 0) {
                boolean buy = o.side() == AccountFeed.Side.BUY;
                all.addArray().add(Px.toDecimal(o.price())).add(buy ? Look.GOOD : Look.BAD)
                        .add((buy ? "BUY " : "SELL ") + plain(o.remaining()) + " " + o.type());
            }
        }
        return all.toString();
    }

    private static String plain(BigDecimal shares) {
        return shares.stripTrailingZeros().toPlainString();
    }
}
