package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.OrderManager;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Switches between simulated and real orders. Every launch starts simulated. The only way to real orders
 * is typing LIVE here: there is no setting, option or shortcut for it, and none may be added.
 */
public final class ModeSwitch extends HBox {

    static final String WORD = "LIVE";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US);

    private final LadderPane ladder;
    private final OrderManager simulated;
    private final Supplier<OrderManager> connect;
    private final Callable<Instant> loginExpires;
    private final Region window;
    private final Label text = new Label();
    private final TextField typed = new TextField();
    private final Button button = new Button();
    private final Button cancel = new Button("Cancel");
    /** Made the first time real orders are switched on, then kept. */
    private OrderManager real;
    private boolean live;
    private boolean asking;
    private String login = "";
    private boolean loginEnding;

    /**
     * @param connect      makes the order manager that trades for real
     * @param loginExpires when the Schwab login ends. It may block, so it is not called on the UI thread
     * @param window       gets a red frame while orders are real
     */
    public ModeSwitch(LadderPane ladder, OrderManager simulated, Supplier<OrderManager> connect, Callable<Instant> loginExpires, Region window) {
        super(8);
        this.ladder = ladder;
        this.simulated = simulated;
        this.connect = connect;
        this.loginExpires = loginExpires;
        this.window = window;
        setAlignment(Pos.CENTER_RIGHT);
        typed.setPromptText(WORD);
        typed.setPrefColumnCount(5);
        typed.getStyleClass().add(Styles.SMALL);
        typed.setOnAction(e -> {
            if (typed.getText().equals(WORD)) {
                goLive();
            } else {
                typed.pseudoClassStateChanged(Styles.STATE_DANGER, true);
            }
        });
        typed.textProperty().addListener((o, before, now) -> typed.pseudoClassStateChanged(Styles.STATE_DANGER, false));
        typed.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                ask(false);
            }
        });
        for (Button b : List.of(button, cancel)) {
            b.getStyleClass().add(Styles.SMALL);
            b.setFocusTraversable(false);
        }
        for (Region r : List.of(typed, button, cancel)) {
            r.setMinWidth(Region.USE_PREF_SIZE);
        }
        text.setMinWidth(0);
        cancel.setOnAction(e -> ask(false));
        button.setOnAction(e -> {
            if (live) {
                goBack();
            } else {
                ask(true);
            }
        });
        show();
    }

    boolean isLive() {
        return live;
    }

    /** For when the window closes. */
    void close() {
        live = false;
    }

    private void ask(boolean on) {
        asking = on;
        typed.clear();
        show();
        if (on) {
            typed.requestFocus();
        }
    }

    private void goLive() {
        String busy = simulated.busy();
        if (busy != null) {
            ladder.hint(busy);
            return;
        }
        if (real == null) {
            real = connect.get();
        }
        live = true;
        asking = false;
        typed.clear();
        ladder.trade(real, true);
        show();
        checkLogin();
    }

    private void goBack() {
        String busy = real.busy();
        if (busy != null) {
            ladder.hint(busy);
            return;
        }
        live = false;
        ladder.trade(simulated, false);
        ladder.hint("Simulated again. Anything open at Schwab stays open there");
        show();
    }

    /** Looks every few minutes, because without a login nothing can be cancelled from here. */
    private void checkLogin() {
        Thread.ofVirtual().start(() -> {
            Instant ends;
            try {
                ends = loginExpires.call();
            } catch (Exception e) {
                ends = null;
            }
            Instant found = ends;
            Platform.runLater(() -> {
                login = found == null ? "Not logged in" : "Login ends " + WHEN.format(found.atZone(ZoneId.systemDefault()));
                loginEnding = found == null || found.isBefore(Instant.now().plus(Duration.ofDays(1)));
                show();
            });
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException e) {
                return;
            }
            Platform.runLater(() -> {
                if (live) {
                    checkLogin();
                }
            });
        });
    }

    private void show() {
        if (asking) {
            text.setText("Real money! Type " + WORD + ", Return:");
            text.setStyle("-fx-text-fill: #ff7b72; -fx-font-weight: bold;");
            getChildren().setAll(text, typed, cancel);
        } else {
            text.setText(live ? login : "Orders are simulated");
            text.setStyle("-fx-text-fill: " + (live && loginEnding ? "#ffb86b" : "#8b949e") + ";");
            button.setText(live ? "Back to simulated" : "Go live…");
            getChildren().setAll(text, button);
        }
        window.setStyle(live ? "-fx-border-color: #da3633; -fx-border-width: 4; -fx-background-color: #2d1517;" : "");
    }
}
