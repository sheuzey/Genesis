package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.Hours;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.List;

/** How the next order goes out: its size, regular or extended hours, and whether it asks first. */
final class OrderBar {

    private static final int STEP = 200;
    /** The most the quantity box has room for. */
    static final long MOST_SHARES = 999_999;

    private final TextField quantity = new TextField("100");
    private final ToggleButton regular = new ToggleButton("REG");
    private final ToggleButton extended = new ToggleButton("EXT");
    private final ToggleButton autoSend = new ToggleButton("Auto Send: off");
    private final FlowBar bar = new FlowBar(6, Look.ROW_PADDING);

    /**
     * @param onQuantity called after the size changed
     * @param onHours    called after REG or EXT was chosen, by the user or by {@link #choose}
     */
    OrderBar(Runnable onQuantity, Runnable onHours) {
        quantity.setPrefColumnCount(5);
        quantity.getStyleClass().add(Styles.SMALL);
        quantity.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().matches("\\d{0,6}") ? c : null));
        Button up = arrow("▲", STEP);
        Button down = arrow("▼", -STEP);
        quantity.textProperty().addListener((o, before, now) -> {
            up.setDisable(quantity() + STEP > MOST_SHARES);
            down.setDisable(quantity() == 0);
            onQuantity.run();
        });
        HBox box = new HBox(2, new Label("Qty "), quantity, new VBox(1, up, down));
        box.setAlignment(Pos.CENTER_LEFT);
        bar.left(box);
        for (int preset : new int[]{100, 300, 500, 1_000, 2_000}) {
            Button b = new Button(preset < 1_000 ? String.valueOf(preset) : preset / 1_000 + "k");
            Look.small(b);
            b.setOnAction(e -> quantity.setText(String.valueOf(preset)));
            bar.left(b);
        }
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

    /** One of the two small buttons beside the quantity. It stops at zero, where nothing can be sent. */
    private Button arrow(String text, int by) {
        Button b = new Button(text);
        b.setFocusTraversable(false);
        b.setStyle("-fx-font-size: 7; -fx-padding: 0; -fx-background-radius: 3; -fx-border-radius: 3;");
        b.setMinSize(20, 13);
        b.setPrefSize(20, 13);
        b.setMaxSize(20, 13);
        b.setTooltip(new Tooltip((by > 0 ? "Add " : "Take off ") + Math.abs(by) + " shares"));
        b.setOnAction(e -> quantity.setText(String.valueOf(Math.max(0, quantity() + by))));
        return b;
    }

    FlowBar view() {
        return bar;
    }

    long quantity() {
        return quantity.getText().isEmpty() ? 0 : Long.parseLong(quantity.getText());
    }

    void quantity(long shares) {
        quantity.setText(String.valueOf(shares));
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
