package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.chart.StockDay;
import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.ui.SavedWindows.Saved;
import com.heuzey.genesis.ui.SavedWindows.Settings;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.event.Event;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/** One window: charts, a ladder and a tape for one symbol, with its own choice between simulated and real orders. */
final class LadderWindow {

    /** How many frames a window needs at most to get its size. */
    private static final int SETTLING = 30;
    /** From this width on, the bar at the top has the name of the app and buttons with whole words. */
    private static final double ROOMY = 780;
    private static final long TICK_EVERY = 250_000_000L;

    private final Stage stage;
    private final SymbolContext context = new SymbolContext();
    private final StockDay stock;
    private final LadderPane ladder;
    private final TapePane tape;
    private final ModeSwitch mode;
    /** The ladder and the tape. */
    private final SplitPane views;
    /** The charts and the news, if there are any, and then the other views. */
    private final SplitPane all = new SplitPane();
    private final ChartArea charts;
    private final ToggleButton news = new ToggleButton("News");
    /** All of these, and in front of them a view that fills the window. */
    private final StackPane content = new StackPane(all);
    private final ResourceBadge resources;
    /** Null on the simulated market, which connects to nothing. */
    private final ConnectionsButton connections;
    /** The last place that was neither minimized nor full screen. */
    private Saved bounds;
    private long refusedAt;
    /** Where the dividers belong. They move while a window gets its size, so the next few frames put them back. */
    private double divider;
    private double share;
    private int settling = SETTLING;
    private long nextTick;

    LadderWindow(Stage stage, Saved place, LadderWindows windows, LadderWindows.Services services) {
        this.stage = stage;
        bounds = place;
        OrderManager simulated = services.orders().manager();
        stock = new StockDay(services.trades(), services.depth(), services.history());
        // First, because the views show what is in it.
        context.onChange(stock::load);
        ladder = new LadderPane(context, services.depth(), services.trades(), services.history(), services.drawings(), simulated, stock,
                services.tools().facts(), services.browser());
        ladder.onNearHalt(windows::nearHalt);
        tape = new TapePane(context, services.trades());
        tape.alsoShow(ladder::timings);
        SymbolBox symbol = new SymbolBox(context);
        context.onChange(s -> {
            stage.setTitle(s == null ? "Genesis" : "Genesis: " + s);
            if (s != null) {
                services.onLoad().run();
            }
        });

        views = new SplitPane(ladder, tape);
        views.setMinWidth(SavedWindows.MIN_WIDTH - 20);
        divider = place.divider();
        all.getItems().add(views);
        charts = new ChartArea(services, stock, ladder::orders, ladder::accountDay, this::cover, this::withoutCharts);
        ladder.onHint(() -> charts.expand(-1));
        ladder.restore(place.settings().step(), place.settings().quantity(), place.settings().offset(), place.settings().volume());
        tape.restore(place.settings().minimumSize(), place.settings().columns());
        BorderPane root = new BorderPane(content);
        resources = new ResourceBadge(() -> windows.openJavaSettings(stage));
        mode = services.connect() == null ? null : new ModeSwitch(ladder, simulated, () -> services.connect().get().manager(), root);
        connections = services.connections() == null ? null : new ConnectionsButton(() -> windows.openConnections(stage));
        root.setTop(topBar(symbol, () -> windows.openBeside(this), () -> windows.openBlotter(stage), () -> windows.openScanner(stage)));
        Scene scene = new Scene(root);
        shortcut(scene, KeyCode.D, tape::toggleDebug);
        shortcut(scene, KeyCode.N, () -> windows.openBeside(this));
        shortcut(scene, KeyCode.COMMA, () -> windows.openJavaSettings(stage));
        shortcut(scene, KeyCode.W, () -> Event.fireEvent(stage, new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
        if (services.debug()) {
            tape.toggleDebug();
        }

        stage.setTitle("Genesis");
        stage.setScene(scene);
        stage.setMinWidth(place.minWidth());
        stage.setMinHeight(SavedWindows.MIN_HEIGHT);
        stage.setX(place.x());
        stage.setY(place.y());
        stage.setWidth(place.width());
        stage.setHeight(place.height());
        if (place.charts() != null) {
            charts.open(place.charts());
            showCharts(place.share());
            charts.expand(place.settings().expanded());
        }
        stage.setOnCloseRequest(e -> {
            windows.save();
            if (mustStay()) {
                e.consume();
            }
        });
        stage.setOnHidden(e -> {
            close();
            windows.closed(this);
        });
        stage.focusedProperty().addListener((o, before, now) -> {
            if (now) {
                windows.toFront(this);
            }
        });
        stage.show();
        symbol.requestFocus();
        context.onChange(charts::load);
        if (place.symbol() != null) {
            context.load(place.symbol());
        }
    }

    private HBox topBar(SymbolBox symbol, Runnable openAnother, Runnable openBlotter, Runnable openScanner) {
        Label name = new Label("Genesis");
        name.getStyleClass().add(Styles.TITLE_4);
        name.setMinWidth(Region.USE_PREF_SIZE);
        Button another = new Button();
        button(another, "Open another ladder (Cmd+N)", openAnother);
        Button chart = new Button();
        button(chart, "Add a chart at the left of the ladder", () -> addView(charts::addChart));
        button(news, "Show or hide the news of this stock", () -> addView(charts::toggleNews));
        Button blotter = new Button("Blotter");
        button(blotter, "The day's orders, trades, and profit or loss", openBlotter);
        Button scanner = new Button();
        button(scanner, "Stocks that move a lot on much volume, and all halts", openScanner);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);

        HBox top = new HBox(name, symbol, another, chart, news, blotter, scanner, gap);
        if (connections != null) {
            top.getChildren().add(connections);
        }
        if (mode != null) {
            mode.setMinWidth(Region.USE_PREF_SIZE);
            top.getChildren().add(mode);
        }
        top.getChildren().add(resources);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(10, 14, 10, 14));
        top.setStyle("-fx-border-color: transparent transparent " + Look.LINE + " transparent;");
        // The title bar has the name too, so it is the first to go when space runs short.
        BooleanBinding roomy = top.widthProperty().greaterThan(ROOMY);
        another.textProperty().bind(Bindings.when(roomy).then("New window").otherwise("+"));
        chart.textProperty().bind(Bindings.when(roomy).then("Add chart").otherwise("+ Chart"));
        scanner.textProperty().bind(Bindings.when(roomy).then("Scanner").otherwise("Scan"));
        top.spacingProperty().bind(Bindings.when(roomy).then(14).otherwise(7));
        name.visibleProperty().bind(roomy);
        name.managedProperty().bind(name.visibleProperty());
        return top;
    }

    private static void button(ButtonBase b, String help, Runnable action) {
        Look.small(b);
        b.setTooltip(new Tooltip(help));
        b.setOnAction(e -> action.run());
    }

    /** With Cmd. */
    private static void shortcut(Scene scene, KeyCode key, Runnable action) {
        scene.getAccelerators().put(new KeyCodeCombination(key, KeyCombination.SHORTCUT_DOWN), action);
    }

    // The charts and the news

    private void showCharts(double part) {
        share = part;
        all.getItems().addFirst(charts);
        settling = SETTLING;
    }

    /** The views behind it stay as they are, but nothing there can be seen, clicked or reached with Tab. */
    private void cover(DockedPane view) {
        content.getChildren().setAll(all);
        if (view != null) {
            content.getChildren().add(view);
        }
        all.setVisible(view == null);
    }

    private boolean isFree() {
        return !stage.isFullScreen() && !stage.isMaximized();
    }

    /** The first one widens the window at the left, so the ladder stays under the mouse. */
    private void addView(Runnable add) {
        if (!charts.isEmpty()) {
            add.run();
            return;
        }
        Saved before = state();
        divider = before.divider();
        Saved wider = SavedWindows.withChart(before, LadderWindows.screens());
        add.run();
        showCharts(wider.share());
        if (isFree()) {
            stage.setX(wider.x());
            stage.setWidth(wider.width());
        }
        stage.setMinWidth(wider.minWidth());
    }

    /** The opposite, after the last one was closed. */
    private void withoutCharts() {
        divider = views.getDividerPositions()[0];
        double width = Math.max(SavedWindows.MIN_WIDTH, stage.getWidth() * (1 - all.getDividerPositions()[0]));
        all.getItems().remove(charts);
        stage.setMinWidth(SavedWindows.MIN_WIDTH);
        if (isFree()) {
            stage.setX(stage.getX() + stage.getWidth() - width);
            stage.setWidth(width);
        }
        settling = SETTLING;
    }

    /** Holds a window back once if a real order or Flatten is under way, because closing would hide how it ends. */
    private boolean mustStay() {
        String busy = isLive() ? ladder.busy() : null;
        long now = System.nanoTime();
        if (busy == null || refusedAt != 0 && now - refusedAt < 10_000_000_000L) {
            return false;
        }
        refusedAt = now;
        ladder.hint(busy + ". Close again to close anyway");
        return true;
    }

    void frame(long now) {
        if (settling > 0) {
            settling--;
            views.setDividerPositions(divider);
            if (!charts.isEmpty()) {
                all.setDividerPositions(share);
            }
        }
        if (now >= nextTick) {
            nextTick = now + TICK_EVERY;
            stock.tick(charts.wanted(), ladder.showsVolume());
        }
        ladder.pivots(charts.pivots());
        ladder.frame(now);
        tape.frame(now);
        charts.frame(now);
        news.setSelected(charts.hasNews());
    }

    void show(Connections c) {
        connections.show(c);
    }

    void show(ResourceUse use) {
        resources.show(use);
    }

    void load(String symbol) {
        context.load(symbol);
    }

    boolean isLive() {
        return mode != null && mode.isLive();
    }

    void toFront() {
        stage.toFront();
        stage.requestFocus();
    }

    /** Where the window is now. While minimized or full screen, where it was before. */
    Saved state() {
        double split = settling > 0 ? divider : views.getDividerPositions()[0];
        double part = charts.isEmpty() ? 0 : settling > 0 ? share : all.getDividerPositions()[0];
        Dock<PaneSetup> layout = charts.setups();
        String symbol = context.symbol().orElse(null);
        Settings settings = new Settings(charts.expanded(), ladder.step(), ladder.quantity(), ladder.offset(), ladder.showsVolume(), tape.minimumSize(), tape.columns());
        if (!stage.isIconified() && !stage.isFullScreen()) {
            bounds = new Saved(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), split, part, layout, symbol, settings);
        }
        return new Saved(bounds.x(), bounds.y(), bounds.width(), bounds.height(), split, part, layout, symbol, settings);
    }

    private void close() {
        if (mode != null) {
            mode.close();
        }
        ladder.close();
        tape.close();
        charts.close();
        stock.close();
    }
}
