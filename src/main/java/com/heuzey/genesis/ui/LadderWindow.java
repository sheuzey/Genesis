package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.login.Connections;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.ui.SavedWindows.Saved;
import javafx.beans.binding.Bindings;
import javafx.event.Event;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/** One window: a ladder and a tape for one symbol, with its own choice between simulated and real orders. */
final class LadderWindow {

    private final Stage stage;
    private final SymbolContext context = new SymbolContext();
    private final LadderPane ladder;
    private final TapePane tape;
    private final ModeSwitch mode;
    private final SplitPane views;
    private final ResourceBadge resources = new ResourceBadge();
    /** Null on the simulated market, which connects to nothing. */
    private final ConnectionsButton connections;
    private Saved bounds;
    private long refusedAt;
    /** Where the divider belongs. It moves while a new window gets its size, so the first frames put it back. */
    private final double divider;
    private int settling = 30;

    LadderWindow(Stage stage, Saved place, LadderWindows windows, LadderWindows.Services services) {
        this.stage = stage;
        OrderManager simulated = services.orders().manager();
        ladder = new LadderPane(context, services.depth(), simulated);
        tape = new TapePane(context, services.trades());
        tape.alsoShow(ladder::timings);
        TextField symbol = new TextField();
        symbol.setPromptText("Symbol");
        symbol.setPrefColumnCount(8);
        symbol.setOnAction(e -> symbol.pseudoClassStateChanged(Styles.STATE_DANGER, !context.load(symbol.getText())));
        // Tab loads like Return, then moves on to the quantity. It does not reload a symbol that is already there.
        symbol.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            boolean changed = !symbol.getText().strip().equalsIgnoreCase(context.symbol().orElse(""));
            if (e.getCode() == KeyCode.TAB && !e.isShiftDown() && changed && !context.load(symbol.getText())) {
                symbol.pseudoClassStateChanged(Styles.STATE_DANGER, true);
                e.consume();
            }
        });
        // An empty box must never stand next to a ladder that still trades the old symbol.
        symbol.textProperty().addListener((o, before, now) -> {
            symbol.pseudoClassStateChanged(Styles.STATE_DANGER, false);
            if (now.isBlank()) {
                context.load("");
            }
        });
        context.onChange(s -> {
            if (s == null) {
                stage.setTitle("Genesis");
                return;
            }
            symbol.setText(s);
            symbol.selectAll();
            stage.setTitle("Genesis: " + s);
            services.onLoad().run();
        });

        Label name = new Label("Genesis");
        name.getStyleClass().add(Styles.TITLE_4);
        Button another = new Button();
        another.getStyleClass().add(Styles.SMALL);
        another.setFocusTraversable(false);
        another.setTooltip(new Tooltip("Open another ladder (Cmd+N)"));
        another.setOnAction(e -> windows.openBeside(this));
        for (Region r : new Region[]{name, another}) {
            r.setMinWidth(Region.USE_PREF_SIZE);
        }
        HBox top = new HBox(14, name, symbol, another);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(10, 14, 10, 14));
        top.setStyle("-fx-border-color: transparent transparent #21262d transparent;");

        views = new SplitPane(ladder, tape);
        divider = place == null ? 0.6 : place.divider();
        views.setDividerPositions(divider);
        BorderPane root = new BorderPane(views, top, null, null, null);
        if (services.connect() != null) {
            mode = new ModeSwitch(ladder, simulated, () -> services.connect().get().manager(), root);
            mode.setMinWidth(Region.USE_PREF_SIZE);
        } else {
            mode = null;
        }
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        top.getChildren().add(gap);
        if (services.connections() != null) {
            connections = new ConnectionsButton(() -> windows.openConnections(stage));
            top.getChildren().add(connections);
        } else {
            connections = null;
        }
        if (mode != null) {
            top.getChildren().add(mode);
        }
        top.getChildren().add(resources);
        // The title bar has the name too, so it is the first to go when space runs short.
        another.textProperty().bind(Bindings.when(top.widthProperty().greaterThan(780)).then("New window").otherwise("+"));
        name.visibleProperty().bind(top.widthProperty().greaterThan(780));
        name.managedProperty().bind(name.visibleProperty());
        Scene scene = new Scene(root, 1300, 880);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN), tape::toggleDebug);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN), () -> windows.openBeside(this));
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN),
                () -> Event.fireEvent(stage, new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
        if (services.debug()) {
            tape.toggleDebug();
        }

        stage.setTitle("Genesis");
        stage.setScene(scene);
        stage.setMinWidth(SavedWindows.MIN_WIDTH);
        stage.setMinHeight(SavedWindows.MIN_HEIGHT);
        if (place != null) {
            stage.setX(place.x());
            stage.setY(place.y());
            stage.setWidth(place.width());
            stage.setHeight(place.height());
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
        if (place != null && place.symbol() != null) {
            context.load(place.symbol());
        }
    }

    /** Holds a window back once if a real order or Flatten is under way, because closing would hide how it ends. */
    private boolean mustStay() {
        String busy = mode != null && mode.isLive() ? ladder.busy() : null;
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
        }
        ladder.frame(now);
        tape.frame(now);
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

    /** Where the window is now. While minimized or full screen, where it was before. */
    Saved state() {
        double split = settling > 0 ? divider : views.getDividerPositions()[0];
        String symbol = context.symbol().orElse(null);
        if (bounds == null || !stage.isIconified() && !stage.isFullScreen()) {
            bounds = new Saved(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), split, symbol);
        }
        return new Saved(bounds.x(), bounds.y(), bounds.width(), bounds.height(), split, symbol);
    }

    private void close() {
        if (mode != null) {
            mode.close();
        }
        ladder.close();
        tape.close();
    }
}
