package com.heuzey.genesis.ui;

import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

/** A drawn table: a header and rows of one height, filling its space. The ladder and the tape are both one. */
abstract class RowCanvas extends Region {

    static final double ROW = 21;
    static final double HEADER = 26;

    static final Color BACKGROUND = Color.web(Look.BACKGROUND);
    static final Color LINE = Color.web(Look.LINE);
    static final Color MUTED = Color.web(Look.MUTED);
    static final Color TEXT = Color.web(Look.TEXT);
    static final Color BRIGHT = Color.web(Look.BRIGHT);
    static final Color BUY = Color.web(Look.BUY);
    static final Color SELL = Color.web(Look.SELL);

    static final Font NUMBERS = Font.font("Menlo", 13);
    static final Font LABELS = Font.font("System", FontWeight.SEMI_BOLD, 11);

    private final Canvas canvas = new Canvas();
    private boolean redraw = true;

    RowCanvas() {
        getChildren().add(canvas);
    }

    final GraphicsContext graphics() {
        return canvas.getGraphicsContext2D();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        redraw = true;
    }

    final void redraw() {
        redraw = true;
    }

    /** True once after the size or a column changed, so everything must be drawn again. */
    final boolean takeRedraw() {
        boolean r = redraw;
        redraw = false;
        return r;
    }

    /** False while a chart covers it. Drawing would only cost time then. */
    final boolean isShown() {
        for (Node n = this; n != null; n = n.getParent()) {
            if (!n.isVisible()) {
                return false;
            }
        }
        return true;
    }

    final int visibleRows() {
        return Math.max(1, (int) ((getHeight() - HEADER) / ROW));
    }

    static void text(GraphicsContext g, Font font, Color color, TextAlignment align, String s, double x, double y, double most) {
        g.setFont(font);
        g.setFill(color);
        g.setTextAlign(align);
        g.fillText(s, x, y, Math.max(1, most));
    }
}
