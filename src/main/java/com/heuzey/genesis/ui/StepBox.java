package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/** A whole number to type, with two small buttons that change it in steps. They stop at zero, or at {@link #least}. */
final class StepBox extends HBox {

    private final TextField text = new TextField();
    private final int step;
    private final Button down;
    private long least;

    /**
     * @param name     in front of the box
     * @param digits   how many it has room for
     * @param unit     what the number counts, for the tooltips of the buttons
     * @param onChange called after it changed
     */
    StepBox(String name, int digits, int step, String unit, Runnable onChange) {
        super(2);
        this.step = step;
        text.setPrefColumnCount(Math.max(1, digits - 1));
        text.getStyleClass().add(Styles.SMALL);
        text.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().matches("\\d{0," + digits + "}") ? c : null));
        Button up = arrow("▲", "Add " + step + " " + unit, step);
        down = arrow("▼", "Take off " + step + " " + unit, -step);
        long most = most(digits);
        text.textProperty().addListener((o, before, now) -> {
            up.setDisable(value() + step > most);
            down.setDisable(value() <= least);
            onChange.run();
        });
        down.setDisable(true);
        getChildren().addAll(new Label(name + " "), text, new VBox(1, up, down));
        setAlignment(Pos.CENTER_LEFT);
    }

    /** The largest number with this many digits. */
    static long most(int digits) {
        return Math.powExact(10L, digits) - 1;
    }

    private Button arrow(String sign, String help, int by) {
        Button b = new Button(sign);
        b.setFocusTraversable(false);
        b.setStyle("-fx-font-size: 7; -fx-padding: 0; -fx-background-radius: 3; -fx-border-radius: 3;");
        b.setMinSize(20, 13);
        b.setPrefSize(20, 13);
        b.setMaxSize(20, 13);
        b.setTooltip(new Tooltip(help));
        b.setOnAction(e -> value(Math.max(least, value() + by)));
        return b;
    }

    /** Leaves the box empty for zero, with a pale 0 in it. Then a number can be typed without removing the 0 first. */
    StepBox emptyForZero() {
        text.setPromptText("0");
        return this;
    }

    /** The buttons go no lower than this. */
    StepBox least(long number) {
        least = number;
        down.setDisable(value() <= least);
        return this;
    }

    StepBox help(String help) {
        text.setTooltip(new Tooltip(help));
        return this;
    }

    long value() {
        return text.getText().isEmpty() ? 0 : Long.parseLong(text.getText());
    }

    void value(long number) {
        text.setText(number == 0 && !text.getPromptText().isEmpty() ? "" : String.valueOf(number));
    }
}
