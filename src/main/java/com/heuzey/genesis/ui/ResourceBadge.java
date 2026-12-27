package com.heuzey.genesis.ui;

import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.SVGPath;

/** A small chip icon with the app's processor and memory use beside it. */
final class ResourceBadge extends HBox {

    /** A 14 by 14 chip: the body with a hole for the core, and two pins on each side. */
    private static final String CHIP = "M2.5 2.5H11.5V11.5H2.5Z M4 4V10H10V4Z M5.5 5.5H8.5V8.5H5.5Z"
            + "M4.5 0H5.7V2.5H4.5Z M8.3 0H9.5V2.5H8.3Z M4.5 11.5H5.7V14H4.5Z M8.3 11.5H9.5V14H8.3Z"
            + "M0 4.5H2.5V5.7H0Z M0 8.3H2.5V9.5H0Z M11.5 4.5H14V5.7H11.5Z M11.5 8.3H14V9.5H11.5Z";

    private final Label cpu = line();
    private final Label memory = line();

    /** @param open opens the settings for it */
    ResourceBadge(Runnable open) {
        super(6);
        SVGPath chip = new SVGPath();
        chip.setContent(CHIP);
        chip.setFillRule(FillRule.EVEN_ODD);
        chip.setFill(Color.web(Look.MUTED));
        VBox lines = new VBox(cpu, memory);
        lines.setAlignment(Pos.CENTER_LEFT);
        // Wide enough for "1.25 GB" and "1400%", so nothing beside it moves when the numbers change.
        lines.setMinWidth(46);
        lines.setMaxWidth(46);
        getChildren().addAll(chip, lines);
        setAlignment(Pos.CENTER_RIGHT);
        setMinWidth(Region.USE_PREF_SIZE);
        Tooltip.install(this, new Tooltip("Processor and memory use of Genesis, all windows together.\n"
                + "100% is one full processor core, as in Activity Monitor.\nClick to choose how much memory it may take (Cmd+,)."));
        setCursor(Cursor.HAND);
        setOnMouseClicked(e -> open.run());
    }

    private static Label line() {
        Label l = new Label("–");
        l.setStyle("-fx-font-family: Menlo; -fx-font-size: 10; " + Look.textFill(Look.MUTED));
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    void show(ResourceUse use) {
        cpu.setText(use.cpu());
        memory.setText(use.memory());
    }
}
