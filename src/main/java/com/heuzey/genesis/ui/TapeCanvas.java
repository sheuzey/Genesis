package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeRow;
import com.heuzey.genesis.tape.TapeScroll;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Draws the visible part of the tape, newest trade first. */
final class TapeCanvas extends Region {

    private static final double ROW = 21;
    private static final double HEADER = 26;
    private static final double PAD = 14;

    private static final Color BACKGROUND = Color.web("#0d1117");
    private static final Color STRIPE = Color.web("#11161d");
    private static final Color LINE = Color.web("#21262d");
    private static final Color MUTED = Color.web("#8b949e");
    private static final Color TEXT = Color.web("#c9d1d9");
    private static final Color BRIGHT = Color.web("#ffffff");
    private static final Color GREEN = Color.web("#176f2c");
    private static final Color RED = Color.web("#a02020");
    private static final Color AMBER = Color.web("#d29922");
    private static final Color GAP = Color.web("#2d2410");
    private static final Color THUMB = Color.web("#30363d");

    private static final Font NUMBERS = Font.font("Menlo", 13);
    private static final Font LABELS = Font.font("System", FontWeight.SEMI_BOLD, 11);
    private static final Font MESSAGE = Font.font("System", 14);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(FeedInfo.MARKET);

    private static final int TIME_COLUMN = 0;
    private static final int PRICE_COLUMN = 1;
    private static final int SIZE_COLUMN = 2;

    private final ColumnWidths columns = new ColumnWidths(new double[]{150, 120, 120}, new double[]{118, 70, 70});
    private final Canvas canvas = new Canvas();
    private final DecimalFormat sizes = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.US));
    private boolean redraw = true;
    private int dragging = -1;

    TapeCanvas() {
        getChildren().add(canvas);
        setMinSize(320, 120);
        addEventHandler(MouseEvent.MOUSE_MOVED, e -> setCursor(divider(e) >= 0 ? Cursor.H_RESIZE : Cursor.DEFAULT));
        addEventHandler(MouseEvent.MOUSE_PRESSED, e -> {
            dragging = divider(e);
            if (dragging >= 0 && e.getClickCount() == 2) {
                columns.reset(dragging);
                dragging = -1;
                redraw = true;
            }
        });
        addEventHandler(MouseEvent.MOUSE_DRAGGED, e -> {
            if (dragging >= 0) {
                columns.drag(dragging, e.getX(), getWidth());
                redraw = true;
            }
        });
        addEventHandler(MouseEvent.MOUSE_RELEASED, e -> dragging = -1);
    }

    private int divider(MouseEvent e) {
        return e.getY() <= HEADER ? columns.dividerAt(e.getX()) : -1;
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        redraw = true;
    }

    /** True once after the canvas or a column changed size and must be drawn again. */
    boolean takeRedraw() {
        boolean r = redraw;
        redraw = false;
        return r;
    }

    int visibleRows() {
        return Math.max(1, (int) ((getHeight() - HEADER) / ROW));
    }

    void draw(TapeModel model, TapeScroll scroll, String emptyMessage) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        double time = columns.left(TIME_COLUMN) + PAD;
        double price = columns.right(PRICE_COLUMN) - PAD;
        double size = columns.right(SIZE_COLUMN) - PAD;
        double marks = columns.right(SIZE_COLUMN) + PAD;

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
                        + TIME.format(row.gapEnd()) + ": trades may be missing", time, mid);
                continue;
            }
            boolean colored = !row.cancelled() && row.side() != TapeRow.Side.NEUTRAL;
            if (colored) {
                // One pixel short, so neighboring rows of the same color stay separate.
                g.setFill(row.side() == TapeRow.Side.BUY ? GREEN : RED);
                g.fillRect(0, y, w, ROW - 1);
            } else if ((first - i) % 2 == 1) {
                g.setFill(STRIPE);
                g.fillRect(0, y, w, ROW);
            }
            Color color = colored ? BRIGHT : row.cancelled() ? MUTED : TEXT;
            text(g, NUMBERS, color, TextAlignment.LEFT, TIME.format(row.time()), time, mid);
            text(g, NUMBERS, color, TextAlignment.RIGHT, price(row.price()), price, mid);
            text(g, NUMBERS, color, TextAlignment.RIGHT, sizes.format(row.size()), size, mid);
            String mark = ((row.extended() ? "EXT " : "")
                    + (row.cancelled() ? "CANCELLED" : row.corrected() ? "CORRECTED" : "")).strip();
            if (!mark.isEmpty()) {
                text(g, LABELS, colored ? BRIGHT : AMBER, TextAlignment.LEFT, mark, marks, mid);
            }
            if (row.cancelled()) {
                g.setStroke(MUTED);
                g.strokeLine(time, Math.floor(mid) + 0.5, size, Math.floor(mid) + 0.5);
            }
        }

        text(g, LABELS, MUTED, TextAlignment.LEFT, "TIME (ET)", time, HEADER / 2);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "PRICE", price, HEADER / 2);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "SIZE", size, HEADER / 2);
        g.setStroke(LINE);
        g.strokeLine(0, HEADER - 0.5, w, HEADER - 0.5);
        g.setStroke(THUMB);
        for (int i = 0; i < columns.count(); i++) {
            double x = Math.floor(columns.right(i)) + 0.5;
            g.strokeLine(x, 6, x, HEADER - 6);
        }

        if (count == 0) {
            text(g, MESSAGE, MUTED, TextAlignment.CENTER, emptyMessage, w / 2, h / 2);
        } else if (count > visible) {
            double track = h - HEADER;
            double thumb = Math.max(24, track * visible / count);
            g.setFill(THUMB);
            g.fillRoundRect(w - 6, HEADER + (track - thumb) * (count - 1 - first) / (count - visible), 4, thumb, 4, 4);
        }
    }

    private static void text(GraphicsContext g, Font font, Color color, TextAlignment align, String s, double x, double y) {
        g.setFont(font);
        g.setFill(color);
        g.setTextAlign(align);
        g.fillText(s, x, y);
    }

    /** At least two decimals, and every further one the trade really had. */
    static String price(BigDecimal p) {
        BigDecimal s = p.stripTrailingZeros();
        return s.setScale(Math.max(2, s.scale())).toPlainString();
    }
}
