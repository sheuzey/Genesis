package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.PaneSetup;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;

import java.util.function.Consumer;

/** One of the views in a {@link ChartArea}. Its header is there to drag it by, and has the buttons that every view has. */
abstract class DockedPane extends BorderPane {

    /** Two arrows to opposite corners. A letter for this is far too small. */
    private static final String OUTWARD = "M7 1 H11 V5 M11 1 L7.2 4.8 M5 11 H1 V7 M1 11 L4.8 7.2";
    private static final String INWARD = "M11 5 H7 V1 M7 5 L11 1 M1 7 H5 V11 M5 7 L1 11";

    private final FlowBar header = new FlowBar(4, new Insets(8, 10, 8, 10));
    private final Button size = new Button();
    private final Button shut = new Button("×");
    /** What the help calls it. */
    private final String name;

    /** @param expand makes this view fill the window, or puts it back */
    DockedPane(String name, Consumer<DockedPane> expand, Consumer<DockedPane> close) {
        this.name = name;
        Look.small(size, shut);
        size.setOnAction(e -> expand.accept(this));
        expanded(false);
        shut.setTooltip(new Tooltip("Close " + name));
        shut.setOnAction(e -> close.accept(this));
        header.setCursor(Cursor.OPEN_HAND);
        setTop(header);
        setMinSize(0, 0);
        setStyle("-fx-background-color: " + Look.BACKGROUND + ";");
    }

    /** Fills the header. Call it once. */
    final void header(Node... own) {
        Label grip = new Label("⠿");
        grip.setPadding(new Insets(0, 4, 0, 0));
        grip.setStyle(Look.textFill(Look.MUTED));
        grip.setTooltip(new Tooltip("Drag to move " + name + " next to another view"));
        header.left(grip).left(own).right(size, shut);
    }

    final FlowBar header() {
        return header;
    }

    /** Whether it fills the window now. */
    final void expanded(boolean on) {
        String help = on ? "Back to the ladder and the other views" : "Fill the window with " + name;
        size.setTooltip(new Tooltip(help));
        size.setAccessibleText(help);
        SVGPath arrows = new SVGPath();
        arrows.setContent(on ? INWARD : OUTWARD);
        arrows.setFill(null);
        arrows.setStroke(Color.web(Look.TEXT));
        arrows.setStrokeWidth(1.3);
        size.setGraphic(arrows);
    }

    /** What to save. */
    abstract PaneSetup setup();

    /** For when it is gone for good. */
    abstract void close();
}
