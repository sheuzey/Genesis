package com.heuzey.genesis.ui;

import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/** A drawn table whose columns the user can resize by dragging the lines between them. A double click on one resets them. */
abstract class ColumnCanvas extends RowCanvas {

    static final double PAD = 14;
    static final Color STRIPE = Color.web("#11161d");
    static final Color THUMB = Color.web(Look.BORDER);

    private final ColumnWidths columns;
    private int dragging = -1;

    ColumnCanvas(double[] usual, double[] least) {
        columns = new ColumnWidths(usual, least);
        setMinSize(columns.minimum(), 0);
        addEventHandler(MouseEvent.MOUSE_MOVED, e -> setCursor(divider(e) >= 0 ? Cursor.H_RESIZE : Cursor.DEFAULT));
        addEventHandler(MouseEvent.MOUSE_PRESSED, e -> {
            dragging = divider(e);
            if (dragging >= 0 && e.getClickCount() == 2) {
                columns.reset();
                dragging = -1;
                redraw();
            }
        });
        addEventHandler(MouseEvent.MOUSE_DRAGGED, e -> {
            if (dragging >= 0) {
                columns.drag(dragging, e.getX());
                redraw();
            }
        });
        addEventHandler(MouseEvent.MOUSE_RELEASED, e -> dragging = -1);
    }

    final ColumnWidths columns() {
        return columns;
    }

    private int divider(MouseEvent e) {
        return e.getY() <= HEADER ? columns.dividerAt(e.getX()) : -1;
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        columns.fit(getWidth());
    }

    /** The text of one column, with a little space at its sides. */
    final void column(Font font, Color color, TextAlignment align, String s, int column, double y) {
        double left = columns.left(column) + PAD;
        double right = columns.right(column) - PAD;
        text(graphics(), font, color, align, s, align == TextAlignment.LEFT ? left : right, y, right - left);
    }

    /** The lines of the header. The titles are up to the table. */
    final void header() {
        GraphicsContext g = graphics();
        g.setStroke(LINE);
        g.strokeLine(0, HEADER - 0.5, getWidth(), HEADER - 0.5);
        g.setStroke(THUMB);
        for (int i = 0; i < columns.dividers(); i++) {
            double x = Math.floor(columns.right(i)) + 0.5;
            g.strokeLine(x, 6, x, HEADER - 6);
        }
    }

    /** Shows which part of the rows is on screen. */
    final void scrollBar(int above, int visible, int count) {
        if (count > visible) {
            double track = visible * ROW;
            double thumb = Math.max(24, track * visible / count);
            GraphicsContext g = graphics();
            g.setFill(THUMB);
            g.fillRoundRect(getWidth() - 6, HEADER + (track - thumb) * above / (count - visible), 4, thumb, 4, 4);
        }
    }
}
