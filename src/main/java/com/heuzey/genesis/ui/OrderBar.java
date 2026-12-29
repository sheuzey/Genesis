package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.Hours;
import javafx.scene.control.Button;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;

import java.util.List;

/** How the next order goes out: its size, how far beyond the quote, regular or extended hours, and whether it asks first. */
final class OrderBar {

    private static final int SHARE_DIGITS = 6;
    private static final int CENT_DIGITS = 4;
    /** The most that the two boxes have room for. */
    static final long MOST_SHARES = StepBox.most(SHARE_DIGITS);
    static final long MOST_CENTS = StepBox.most(CENT_DIGITS);

    private final StepBox quantity;
    private final StepBox offset;
    private final ToggleButton regular = new ToggleButton("REG");
    private final ToggleButton extended = new ToggleButton("EXT");
    private final ToggleButton autoSend = new ToggleButton("Auto Send: off");
    private final FlowBar bar = new FlowBar(6, Look.ROW_PADDING);

    /**
     * @param onQuantity called after the size changed
     * @param onOffset   called after the offset changed
     * @param onHours    called after REG or EXT was chosen, by the user or by {@link #choose}
     */
    OrderBar(Runnable onQuantity, Runnable onOffset, Runnable onHours) {
        quantity = new StepBox("Qty", SHARE_DIGITS, 200, "shares", onQuantity);
        quantity.value(100);
        offset = new StepBox("Offset ¢", CENT_DIGITS, 1, "cent", onOffset).emptyForZero()
                .help("Cents added to the price of a buy, or taken off a sell, for Join Bid, Buy Ask, Sell Bid and Join Ask");
        bar.left(quantity);
        for (int preset : new int[]{100, 300, 500, 1_000, 2_000}) {
            Button b = new Button(preset < 1_000 ? String.valueOf(preset) : preset / 1_000 + "k");
            Look.small(b);
            b.setOnAction(e -> quantity.value(preset));
            bar.left(b);
        }
        bar.left(offset);
        hoursButtons(onHours);
        Look.small(autoSend);
        autoSend.setTooltip(new Tooltip("When off, every order asks first"));
        autoSend.selectedProperty().addListener((o, before, on) -> {
            autoSend.setText(on ? "Auto Send: ON" : "Auto Send: off");
            autoSend.setStyle(on ? "-fx-background-color: #9e6a03; -fx-text-fill: white;" : "");
        });
        bar.right(new HBox(regular, extended), autoSend);
        bar.setStyle("-fx-border-color: " + Look.LINE + " transparent transparent transparent;");
    }

    private void hoursButtons(Runnable onHours) {
        ToggleGroup hours = new ToggleGroup();
        for (ToggleButton b : List.of(regular, extended)) {
            b.setToggleGroup(hours);
            Look.small(b);
            b.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
                // One of the two is always on.
                if (b.isSelected()) {
                    e.consume();
                }
            });
        }
        regular.getStyleClass().add(Styles.LEFT_PILL);
        extended.getStyleClass().add(Styles.RIGHT_PILL);
        regular.setTooltip(new Tooltip("Regular hours only"));
        extended.setTooltip(new Tooltip("Pre-market, regular and after-hours, today"));
        regular.setSelected(true);
        hours.selectedToggleProperty().addListener((o, before, now) -> onHours.run());
    }

    FlowBar view() {
        return bar;
    }

    long quantity() {
        return quantity.value();
    }

    void quantity(long shares) {
        quantity.value(shares);
    }

    /** In cents. */
    long offset() {
        return offset.value();
    }

    void offset(long cents) {
        offset.value(cents);
    }

    Hours hours() {
        return extended.isSelected() ? Hours.EXT : Hours.REG;
    }

    void choose(Hours hours) {
        (hours == Hours.EXT ? extended : regular).setSelected(true);
    }

    /** Draws the eye to REG and EXT after they switched by themselves. */
    void glow(boolean on) {
        String style = on ? "-fx-border-color: " + Look.AMBER + "; -fx-border-width: 2;" : "";
        regular.setStyle(style);
        extended.setStyle(style);
    }

    boolean autoSend() {
        return autoSend.isSelected();
    }

    void autoSendOff() {
        autoSend.setSelected(false);
    }
}
