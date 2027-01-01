package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.util.Duration;

import java.math.BigDecimal;

/** A number to type, with up to two digits after the point. An empty box stands for 0, and here that means any number will do. */
final class NumberBox extends HBox {

    /** Typing has stopped after this time. */
    private static final Duration DONE = Duration.millis(500);

    private final TextField text = new TextField();
    private final PauseTransition pause = new PauseTransition(DONE);

    /**
     * @param before   in front of the box
     * @param after    behind it
     * @param onChange called a moment after the user has typed, or at once after Return
     */
    NumberBox(String before, String after, String help, Runnable onChange) {
        super(5);
        text.setPrefColumnCount(3);
        text.setMinWidth(Region.USE_PREF_SIZE);
        text.getStyleClass().add(Styles.SMALL);
        text.setPromptText("any");
        text.setTooltip(new Tooltip(help));
        text.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().matches("\\d{0,5}(\\.\\d{0,2})?") ? c : null));
        pause.setOnFinished(e -> onChange.run());
        text.textProperty().addListener(e -> pause.playFromStart());
        text.setOnAction(e -> {
            pause.stop();
            onChange.run();
        });
        getChildren().addAll(name(before), text);
        if (!after.isEmpty()) {
            getChildren().add(name(after));
        }
        setAlignment(Pos.CENTER_LEFT);
    }

    private static Label name(String text) {
        Label l = new Label(text);
        l.setMinWidth(Region.USE_PREF_SIZE);
        l.setStyle(Look.textFill(Look.MUTED));
        return l;
    }

    BigDecimal value() {
        String typed = text.getText();
        return typed.isEmpty() || typed.equals(".") ? BigDecimal.ZERO : new BigDecimal(typed);
    }

    /** Does not count as a change by the user. */
    void value(BigDecimal number) {
        text.setText(number.signum() == 0 ? "" : number.stripTrailingZeros().toPlainString());
        pause.stop();
    }
}
