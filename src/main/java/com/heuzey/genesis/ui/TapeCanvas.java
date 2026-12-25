package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeRow;
import com.heuzey.genesis.tape.TapeScroll;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.scene.text.TextAlignment;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Draws the visible part of the tape, newest trade first. */
final class TapeCanvas extends RowCanvas {

    private static final double PAD = 14;

    private static final Color STRIPE = Color.web("#11161d");
    private static final Color AMBER = Color.web(Look.AMBER);
    private static final Color GAP = Color.web(Look.AMBER_SHADE);
    private static final Color THUMB = Color.web(Look.BORDER);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(FeedInfo.MARKET);

    private static final int TIME_COLUMN = 0;
    private static final int PRICE_COLUMN = 1;
    private static final int SIZE_COLUMN = 2;

    private final ColumnWidths columns = new ColumnWidths(new double[]{150, 120, 120}, new double[]{118, 70, 70});
    private final DecimalFormat sizes = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.US));
    private int dragging = -1;

    TapeCanvas() {
        setMinSize(columns.minimum(), 120);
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

    ColumnWidths columns() {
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

    void draw(TapeModel model, TapeScroll scroll, String emptyMessage) {
        GraphicsContext g = graphics();
        double w = getWidth();
        double h = getHeight();
        double time = columns.left(TIME_COLUMN) + PAD;
        double price = columns.right(PRICE_COLUMN) - PAD;
        double size = columns.right(SIZE_COLUMN) - PAD;

        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, h);
        g.setTextBaseline(VPos.CENTER);

        int visible = visibleRows();
        int count = model == null ? 0 : model.size();
        int first = scroll.first(count, visible);
        for (int i = 0; i < visible && first - i >= 0; i++) {
            TapeRow row = model.row(first - i);
            double y = HEADER + i * ROW;
            double mid = y + ROW / 2;
            if (row.isGap()) {
                g.setFill(GAP);
                g.fillRect(0, y, w, ROW);
                text(g, LABELS, AMBER, TextAlignment.LEFT, "DISCONNECTED " + TIME.format(row.time()) + " to "
                        + TIME.format(row.gapEnd()) + ": trades may be missing", time, mid, w - 2 * PAD);
                continue;
            }
            boolean colored = !row.cancelled() && row.side() != TapeRow.Side.NEUTRAL;
            if (colored) {
                // One pixel short, so neighboring rows of the same color stay separate.
                g.setFill(row.side() == TapeRow.Side.BUY ? BUY : SELL);
                g.fillRect(0, y, w, ROW - 1);
            } else if ((first - i) % 2 == 1) {
                g.setFill(STRIPE);
                g.fillRect(0, y, w, ROW);
            }
            Color color = colored ? BRIGHT : row.cancelled() ? MUTED : TEXT;
            text(g, NUMBERS, color, TextAlignment.LEFT, TIME.format(row.time()), time, mid, columns.right(TIME_COLUMN) - time);
            text(g, NUMBERS, color, TextAlignment.RIGHT, Px.format(row.price()), price, mid, price - columns.left(PRICE_COLUMN));
            text(g, NUMBERS, color, TextAlignment.RIGHT, sizes.format(row.size()), size, mid, size - columns.left(SIZE_COLUMN));
            if (row.cancelled()) {
                g.setStroke(MUTED);
                g.strokeLine(time, Math.floor(mid) + 0.5, size, Math.floor(mid) + 0.5);
            }
        }

        text(g, LABELS, MUTED, TextAlignment.LEFT, "TIME (ET)", time, HEADER / 2, w);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "PRICE", price, HEADER / 2, w);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "SIZE", size, HEADER / 2, w);
        g.setStroke(LINE);
        g.strokeLine(0, HEADER - 0.5, w, HEADER - 0.5);
        g.setStroke(THUMB);
        for (int i = 0; i < columns.dividers(); i++) {
            double x = Math.floor(columns.right(i)) + 0.5;
            g.strokeLine(x, 6, x, HEADER - 6);
        }

        if (count == 0) {
            WrappedText.draw(g, emptyMessage, MUTED, BACKGROUND, w, h);
        } else if (count > visible) {
            double track = h - HEADER;
            double thumb = Math.max(24, track * visible / count);
            g.setFill(THUMB);
            g.fillRoundRect(w - 6, HEADER + (track - thumb) * (count - 1 - first) / (count - visible), 4, thumb, 4, 4);
        }
    }
}
