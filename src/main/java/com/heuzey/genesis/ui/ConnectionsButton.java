package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.connections.Connections.Light;
import com.heuzey.genesis.connections.Connections.Line;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.shape.Circle;

import java.util.Objects;

/** Shows in the top bar whether the services are connected, and what to do if not. Opens the Connections window. */
final class ConnectionsButton extends Button {

    private static final class Part extends HBox {
        private final String name;
        private final Circle dot = new Circle(4);
        private final Label label = new Label();

        Part(String name) {
            super(6);
            this.name = name;
            label.setMinWidth(0);
            setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(dot, label);
        }

        void show(Line line) {
            dot.setStyle("-fx-fill: " + color(line.light()) + ";");
            label.setText(line.brief().isEmpty() ? name : name + ": " + line.brief());
            label.setStyle(Look.textFill(textColor(line.light())));
        }
    }

    private final Part schwab = new Part("Schwab");
    private final Part alpaca = new Part("Alpaca");
    private final Part databento = new Part("Databento");
    private final Tooltip tip = new Tooltip();
    private Line lastSchwab;
    private Line lastAlpaca;
    private Line lastDatabento;

    ConnectionsButton(Runnable open) {
        getStyleClass().add(Styles.SMALL);
        setFocusTraversable(false);
        setMinWidth(0);
        setTooltip(tip);
        setOnAction(e -> open.run());
    }

    static String color(Light light) {
        return switch (light) {
            case GOOD -> Look.GOOD;
            case BUSY -> Look.AMBER;
            case ACTION -> "#ffb86b";
            case UNKNOWN -> Look.MUTED;
        };
    }

    /** Colored only when there is something to do. */
    static String textColor(Light light) {
        return light == Light.ACTION ? color(light) : Look.TEXT;
    }

    /** Cheap when nothing changed, so it can be called often. */
    void show(Connections c) {
        Line s = c.usesSchwab() ? c.schwab() : null;
        Line a = c.alpaca();
        Line d = c.usesDatabento() ? c.databento() : null;
        if (a.equals(lastAlpaca) && Objects.equals(d, lastDatabento) && Objects.equals(s, lastSchwab)) {
            return;
        }
        lastSchwab = s;
        lastAlpaca = a;
        lastDatabento = d;
        HBox parts = new HBox(14);
        if (s != null) {
            schwab.show(s);
            parts.getChildren().add(schwab);
        }
        // Alpaca then only has older candles and news, so it is just in the tooltip.
        Part prices = d == null ? alpaca : databento;
        prices.show(d == null ? a : d);
        parts.getChildren().add(prices);
        setGraphic(parts);
        tip.setText((s == null ? "" : "Schwab: " + s.full() + "\n") + (d == null ? "" : "Databento: " + d.full() + "\n") + "Alpaca: " + a.full());
    }
}
