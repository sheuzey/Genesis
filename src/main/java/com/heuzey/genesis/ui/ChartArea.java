package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Candles;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.chart.Pivots;
import com.heuzey.genesis.chart.Dock.Side;
import com.heuzey.genesis.chart.NewsSetup;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.StockDay;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The charts of a window and its news, all for its symbol. Dragging one by its header puts it at any side of another one or
 * along a whole edge. Dropped in the middle of another one, the two change places.
 */
final class ChartArea extends StackPane {

    static final double MIN_WIDTH = 320;
    /** This close to an edge of the whole area, a view goes along all of it. */
    private static final double EDGE = 24;
    private static final double DRAG_AFTER = 6;
    private static final long TICK_EVERY = 250_000_000L;
    /** The timeframes that another chart opens with, in this order. */
    private static final List<Timeframe> USUAL = List.of(Timeframe.M1, Timeframe.M5, Timeframe.M15, Timeframe.M30, Timeframe.H1, Timeframe.DAY);
    /** For how many frames the dividers are put back where they belong. They move while the views get their sizes. */
    private static final int SETTLING = 20;

    /**
     * Where a dragged view would go.
     *
     * @param beside null for the edge of the whole area
     * @param side   null to change places
     */
    private record Drop(DockedPane beside, Side side, Bounds place) {
    }

    private final LadderWindows.Services services;
    private final StockDay stock;
    private final Supplier<OrderManager> orders;
    private final Supplier<AccountDay> account;
    private final Consumer<DockedPane> onExpand;
    private final Runnable onEmpty;
    private final Region highlight = new Region();

    /** Null while it is empty. Its sizes are those from before the user last moved a divider: see {@link #now}. */
    private Dock<DockedPane> dock;
    /** Those in the dock. */
    private List<ChartPane> charts = List.of();
    /** The one in the dock, or null. */
    private NewsPane news;
    private final Map<SplitPane, double[]> dividers = new HashMap<>();
    private int settling;
    /** The view that fills the window, outside this area, or null. */
    private DockedPane expanded;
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
    private KeyLevels markedLevels;
    private String marks = "[]";
    private AccountDay drawnAccount;
    private String fills = "[]";
    private List<KeyLevels.Level> pivots = List.of();

    private Point2D pressed;
    private Drop drop;

    /**
     * @param stock    what the window shows. Its owner loads it, before this
     * @param orders   those of the ladder
     * @param account  what the ladder's account did today, or null while it is not known
     * @param onExpand shows this view in front of everything, or null for none
     * @param onEmpty  runs when the last view was closed
     */
    ChartArea(LadderWindows.Services services, StockDay stock, Supplier<OrderManager> orders, Supplier<AccountDay> account, Consumer<DockedPane> onExpand, Runnable onEmpty) {
        this.services = services;
        this.stock = stock;
        this.orders = orders;
        this.account = account;
        this.onExpand = onExpand;
        this.onEmpty = onEmpty;
        setMinWidth(MIN_WIDTH);
        highlight.setStyle("-fx-background-color: rgba(56, 139, 253, 0.25); -fx-border-color: #388bfd; -fx-border-width: 2;");
        highlight.setManaged(false);
        highlight.setMouseTransparent(true);
        highlight.setVisible(false);
    }

    // Which views there are

    boolean isEmpty() {
        return dock == null;
    }

    boolean hasNews() {
        return news != null;
    }

    /** What to save, or null while it is empty. */
    Dock<PaneSetup> setups() {
        return dock == null ? null : now().map(DockedPane::setup);
    }

    void open(Dock<PaneSetup> layout) {
        place(layout.map(s -> switch (s) {
            case ChartSetup c -> chart(c);
            case NewsSetup n -> news(n);
        }));
        load(symbol);
    }

    /** Opens one more chart, in half of the space of the largest one. The first one goes above the news. */
    void addChart() {
        expand(null);
        if (charts.isEmpty()) {
            Dock<DockedPane> first = new Dock.Leaf<>(chart(ChartSetup.DEFAULT));
            place(dock == null ? first : Dock.split(true, List.of(new Dock.Part<>(2.0 / 3, first), new Dock.Part<>(1.0 / 3, now()))));
            follow();
            return;
        }
        List<Timeframe> shown = timeframes();
        Timeframe next = USUAL.stream().filter(t -> !shown.contains(t)).findFirst().orElse(Timeframe.M1);
        ChartPane largest = charts.stream().max(Comparator.comparing(c -> c.getWidth() * c.getHeight())).orElseThrow();
        ChartPane added = chart(new ChartSetup(next, Study.DEFAULT));
        added.show(candles);
        place(now().with(added, largest, largest.getWidth() > 1.4 * largest.getHeight() ? Side.RIGHT : Side.BOTTOM));
    }

    /** Opens the news below everything else, or closes it. */
    void toggleNews() {
        if (news != null) {
            remove(news);
            return;
        }
        expand(null);
        NewsPane added = news(NewsSetup.DEFAULT);
        added.show(symbol);
        place(dock == null ? new Dock.Leaf<>(added) : now().with(added, Side.BOTTOM));
    }

    private ChartPane chart(ChartSetup setup) {
        return movable(new ChartPane(setup, services.drawings(), this::toggle, this::remove, services.browser()));
    }

    private NewsPane news(NewsSetup setup) {
        return movable(new NewsPane(setup, services.news(), this::toggle, this::remove, services.browser()));
    }

    private <P extends DockedPane> P movable(P p) {
        p.header().setOnMousePressed(e -> pressed = new Point2D(e.getSceneX(), e.getSceneY()));
        p.header().setOnMouseDragged(e -> drag(p, e));
        p.header().setOnMouseReleased(e -> release(p));
        return p;
    }

    private void remove(DockedPane p) {
        if (p == expanded) {
            expand(null);
        }
        Dock<DockedPane> rest = now().without(p);
        p.close();
        place(rest);
        if (charts.isEmpty() && candles != null) {
            follow();
        }
        if (rest == null) {
            onEmpty.run();
        }
    }

    private void toggle(DockedPane p) {
        expand(p == expanded ? null : p);
    }

    /** Fills the window with one view, or puts it back where it was. */
    private void expand(DockedPane c) {
        if (c == expanded) {
            return;
        }
        Dock<DockedPane> layout = now();
        expanded = c;
        place(layout);
        layout.items().forEach(p -> {
            p.expanded(p == c);
            p.header().setCursor(c == null ? Cursor.OPEN_HAND : Cursor.DEFAULT);
        });
        onExpand.accept(c);
    }

    /** Which view fills the window, counted as in {@link Dock#items}, or -1. */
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
            dock.items().forEach(DockedPane::close);
        }
        symbol = null;
        follow();
    }

    private List<Timeframe> timeframes() {
        return charts.stream().map(c -> c.setup().timeframe()).distinct().toList();
    }

    // The layout

    private void place(Dock<DockedPane> next) {
        // A view can only be in one place, so the old split panes must let go of theirs first.
        dividers.keySet().forEach(s -> s.getItems().clear());
        dividers.clear();
        dock = next;
        List<DockedPane> all = next == null ? List.of() : next.items();
        charts = all.stream().filter(ChartPane.class::isInstance).map(ChartPane.class::cast).toList();
        news = all.stream().filter(NewsPane.class::isInstance).map(NewsPane.class::cast).findFirst().orElse(null);
        getChildren().clear();
        if (next != null) {
            getChildren().addAll(build(next), highlight);
        }
        settling = SETTLING;
    }

    private Node build(Dock<DockedPane> d) {
        return switch (d) {
            case Dock.Leaf<DockedPane> leaf -> leaf.item() == expanded ? gap : leaf.item();
            case Dock.Split<DockedPane> split -> {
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

    /** The layout with the sizes that the user gave the views. */
    private Dock<DockedPane> now() {
        if (dock != null && settling == 0) {
            dock = read(getChildren().getFirst());
        }
        return dock;
    }

    private Dock<DockedPane> read(Node node) {
        if (!(node instanceof SplitPane pane)) {
            return new Dock.Leaf<>(node == gap ? expanded : (DockedPane) node);
        }
        double[] at = pane.getDividerPositions();
        List<Dock.Part<DockedPane>> parts = new ArrayList<>();
        for (int i = 0; i <= at.length; i++) {
            parts.add(new Dock.Part<>((i < at.length ? at[i] : 1) - (i > 0 ? at[i - 1] : 0), read(pane.getItems().get(i))));
        }
        return Dock.split(pane.getOrientation() == Orientation.VERTICAL, parts);
    }

    // Moving a view

    private void drag(DockedPane moved, MouseEvent e) {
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

    private void release(DockedPane moved) {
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
            Dock<DockedPane> others = now().without(moved);
            place(chosen.beside == null ? others.with(moved, chosen.side) : others.with(moved, chosen.beside, chosen.side));
        }
    }

    private Drop dropAt(DockedPane moved, Point2D p) {
        Bounds all = getLayoutBounds();
        if (dock.items().size() < 2 || !all.contains(p)) {
            return null;
        }
        Side edge = nearest(all, p);
        if (distance(all, p, edge) < EDGE) {
            return new Drop(null, edge, part(all, edge, 1.0 / 3));
        }
        for (DockedPane c : dock.items()) {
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

    /** Compares by the part of the width or height, so that a wide view has room for all four. */
    private static Side nearest(Bounds b, Point2D p) {
        return Arrays.stream(Side.values()).min(Comparator.comparing(s ->
                distance(b, p, s) / (s == Side.LEFT || s == Side.RIGHT ? b.getWidth() : b.getHeight()))).orElseThrow();
    }

    private static Bounds part(Bounds b, Side side, double share) {
        double w = side == Side.LEFT || side == Side.RIGHT ? b.getWidth() * share : b.getWidth();
        double h = side == Side.TOP || side == Side.BOTTOM ? b.getHeight() * share : b.getHeight();
        return new BoundingBox(side == Side.RIGHT ? b.getMaxX() - w : b.getMinX(), side == Side.BOTTOM ? b.getMaxY() - h : b.getMinY(), w, h);
    }

    // What the views show

    /** @param newSymbol null to show nothing */
    void load(String newSymbol) {
        symbol = newSymbol;
        follow();
        if (news != null) {
            news.show(symbol);
        }
    }

    /** Gives the charts their candles. */
    private void follow() {
        candles = symbol == null || charts.isEmpty() ? null : stock.candles();
        drawnAccount = null;
        fills = "[]";
        charts.forEach(c -> c.show(candles));
        pivots = List.of();
    }

    /** The pivot levels on the charts of this window, for its ladder. */
    List<KeyLevels.Level> pivots() {
        return pivots;
    }

    /** What the charts need, and how far back. */
    List<Map.Entry<Timeframe, Span>> wanted() {
        return charts.stream().map(ChartPane::wanted).toList();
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
            marks = marks();
            fills = fills();
            // Where two charts have one in the same area, it has the price of the longer timeframe.
            pivots = Pivots.join(charts.stream().sorted(Comparator.comparing((ChartPane c) -> c.wanted().getKey()).reversed()).map(ChartPane::study).toList())
                    .levels().stream().map(l -> new KeyLevels.Level(l.name(), l.price())).toList();
        }
        if (news != null && (expanded == null || expanded == news)) {
            news.frame(now);
        }
        // One chart per frame at most, because the ladder waits for it.
        for (int i = 0; i < charts.size(); i++) {
            ChartPane c = charts.get((turn + i) % charts.size());
            if (expanded != null && c != expanded) {
                continue;
            }
            if (c.frame(now, marks, fills)) {
                turn += i + 1;
                return;
            }
        }
    }

    /** The key levels, the average price and the open orders, as on the ladder. */
    private String marks() {
        OrderManager m = orders.get();
        KeyLevels levels = services.drawings().showsKeyLevels() ? stock.levels() : KeyLevels.NONE;
        if (m == markedOrders && m.version() == markedVersion && levels.equals(markedLevels)) {
            return marks;
        }
        markedOrders = m;
        markedVersion = m.version();
        markedLevels = levels;
        ArrayNode all = Json.MAPPER.createArrayNode();
        levels.all().forEach(l -> all.addArray().add(Px.toDecimal(l.price())).add(Look.KEY_LEVEL).add(l.name()).add(true));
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

    /** What the ladder's account bought and sold today in this stock, or nothing if the user does not want to see it. The page has times as the chart shows them. */
    private String fills() {
        AccountDay day = services.drawings().showsTrades() ? account.get() : null;
        if (day == drawnAccount) {
            return fills;
        }
        drawnAccount = day;
        ArrayNode all = Json.MAPPER.createArrayNode();
        if (day != null && symbol != null) {
            long ahead = orders.get().ahead();
            for (AccountDay.Entry order : day.orders()) {
                for (AccountDay.Execution e : order.symbol().equals(symbol) ? order.executions() : List.<AccountDay.Execution>of()) {
                    if (e.at() != null) {
                        all.addArray().add(ChartPane.shownTime(e.at().getEpochSecond() - ahead)).add(e.price()).add(e.shares()).add(order.isBuy());
                    }
                }
            }
        }
        return all.toString();
    }

    private static String plain(BigDecimal shares) {
        return shares.stripTrailingZeros().toPlainString();
    }
}
