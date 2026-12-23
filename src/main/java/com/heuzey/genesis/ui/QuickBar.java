package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Side;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The six buttons that trade at the current quote. */
final class QuickBar {

    private final Map<QuickOrder, Button> buttons = new EnumMap<>(QuickOrder.class);
    private final EvenBar bar;
    private QuickOrder hovered;

    QuickBar(Consumer<QuickOrder> trade, Runnable onHover) {
        for (QuickOrder q : QuickOrder.values()) {
            Button b = new Button(q.text);
            Look.small(b);
            b.setStyle("-fx-text-fill: white; -fx-background-color: " + (q.side == Side.BUY ? Look.BUY : Look.SELL) + ";");
            b.setTooltip(new Tooltip(q.help));
            b.setMaxWidth(Double.MAX_VALUE);
            b.setOnAction(e -> trade.accept(q));
            b.setOnMouseEntered(e -> hover(q, onHover));
            b.setOnMouseExited(e -> hover(null, onHover));
            buttons.put(q, b);
        }
        bar = new EvenBar(Look.ROW_PADDING, List.copyOf(buttons.values()));
    }

    EvenBar view() {
        return bar;
    }

    private void hover(QuickOrder q, Runnable onHover) {
        hovered = q;
        onHover.run();
    }

    /** The button under the mouse, or null if there is none that works. */
    QuickOrder hovered() {
        return hovered == null || buttons.get(hovered).isDisabled() ? null : hovered;
    }

    void allowMarketOrders(boolean allowed) {
        buttons.get(QuickOrder.BUY_MARKET).setDisable(!allowed);
        buttons.get(QuickOrder.SELL_MARKET).setDisable(!allowed);
    }
}
