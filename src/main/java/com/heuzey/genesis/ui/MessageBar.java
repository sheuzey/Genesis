package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.OrderManager;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

/** The latest news about orders, or a question with its answers. It never changes height, so the ladder stays put. */
final class MessageBar {

    private final OrderTicket ticket;
    private final Label message = new Label();
    private final Button send = new Button("Send");
    private final Button dismiss = new Button("Don't send");
    private final Button checked = new Button("It does not exist");
    private final HBox bar;

    MessageBar(OrderTicket ticket) {
        this.ticket = ticket;
        message.setMinWidth(0);
        message.setMaxWidth(Double.MAX_VALUE);
        message.setWrapText(true);
        HBox.setHgrow(message, Priority.ALWAYS);
        // The broker's reasons can be longer than the two lines here.
        Tooltip whole = new Tooltip();
        whole.textProperty().bind(message.textProperty());
        whole.setWrapText(true);
        whole.setMaxWidth(420);
        message.tooltipProperty().bind(Bindings.when(message.textTruncatedProperty()).then(whole).otherwise((Tooltip) null));
        Look.small(send, dismiss, checked);
        send.getStyleClass().add(Styles.ACCENT);
        send.setOnAction(e -> ticket.answer(true));
        dismiss.setOnAction(e -> ticket.answer(false));
        checked.setOnAction(e -> ticket.orders().confirmMissing());
        bar = new HBox(6, message, checked, send, dismiss);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(Look.ROW_PADDING);
        // Room for two lines, so a question keeps its price in a narrow ladder.
        Look.fixHeight(bar, 46);
    }

    HBox view() {
        return bar;
    }

    void refresh() {
        String question = ticket.question();
        String hint = ticket.hint();
        boolean asking = question != null;
        show(send, asking);
        show(dismiss, asking);
        show(checked, !asking && ticket.orders().needsCheck());
        String text;
        String color;
        if (asking) {
            text = question;
            color = Look.BRIGHT;
        } else if (!hint.isEmpty()) {
            text = hint;
            color = Look.WARNING;
        } else {
            OrderManager.Notice n = ticket.orders().notice();
            text = n.text();
            color = Look.color(n.tone());
        }
        message.setText(text);
        message.setStyle(Look.textFill(color) + "-fx-font-size: 12;" + (asking ? "-fx-font-weight: bold;" : ""));
    }

    private static void show(Button b, boolean on) {
        b.setVisible(on);
        b.setManaged(on);
    }
}
