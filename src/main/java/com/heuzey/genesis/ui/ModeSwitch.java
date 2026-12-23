package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.OrderManager;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.util.function.Supplier;

/**
 * Switches between simulated and real orders. Every launch starts simulated. The only way to real orders
 * is the button here: there is no setting, option or shortcut for it, and none may be added.
 */
public final class ModeSwitch extends HBox {

    private final LadderPane ladder;
    private final OrderManager simulated;
    private final Supplier<OrderManager> connect;
    private final Region window;
    private final Button button = new Button();
    private final PauseTransition pause = new PauseTransition(javafx.util.Duration.seconds(1));
    /** Made the first time real orders are switched on, then kept. */
    private OrderManager real;
    private boolean live;

    /**
     * @param connect makes the order manager that trades for real
     * @param window  gets a red frame while orders are real
     */
    public ModeSwitch(LadderPane ladder, OrderManager simulated, Supplier<OrderManager> connect, Region window) {
        super(8);
        this.ladder = ladder;
        this.simulated = simulated;
        this.connect = connect;
        this.window = window;
        setAlignment(Pos.CENTER_RIGHT);
        button.getStyleClass().add(Styles.SMALL);
        button.setFocusTraversable(false);
        button.setMinWidth(Region.USE_PREF_SIZE);
        // Going live appears where going back was clicked, so a double click there must not trade for real again.
        pause.setOnFinished(e -> button.setDisable(false));
        getChildren().add(button);
        button.setOnAction(e -> {
            if (live) {
                goBack();
            } else {
                goLive();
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
        ladder.trade(real, true);
        show();
    }

    private void goBack() {
        String busy = real.busy();
        if (busy != null) {
            ladder.hint(busy);
            return;
        }
        live = false;
        ladder.trade(simulated, false);
        button.setDisable(true);
        pause.playFromStart();
        ladder.hint("Simulated again. Anything open at Schwab stays open there");
        show();
    }

    private void show() {
        button.setText(live ? "Back to simulated" : "Go live");
        window.setStyle(live ? "-fx-border-color: #da3633; -fx-border-width: 4; -fx-background-color: #2d1517;" : "");
    }
}
