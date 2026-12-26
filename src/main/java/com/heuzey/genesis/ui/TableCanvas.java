package com.heuzey.genesis.ui;

import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** A table for the blotter: rows that can be in groups, which open and close with a click, and a last row that is always there. */
final class TableCanvas extends ColumnCanvas {

    /**
     * @param usual its width beside the others
     * @param least the narrowest that stays readable
     */
    record Column(String title, boolean isNumber, double usual, double least) {
    }

    /** @param behind a color for the whole cell, or null */
    record Cell(String text, Color color, Color behind) {
        static Cell of(String text) {
            return new Cell(text, TEXT, null);
        }

        static Cell muted(String text) {
            return new Cell(text, MUTED, null);
        }

        /** Green for a gain, red for a loss, as on the ladder. */
        static Cell money(BigDecimal n) {
            int side = n == null ? 0 : n.setScale(2, RoundingMode.HALF_UP).signum();
            return n == null ? muted("–") : side == 0 ? of(Look.money(n)) : new Cell(Look.money(n), BRIGHT, side > 0 ? BUY : SELL);
        }
    }

    sealed interface Row {
    }

    record Cells(List<Cell> cells) implements Row {
    }

    /** @param key tells which one was clicked */
    record Heading(Object key, String text, boolean open) implements Row {
    }

    private static final Color HEADING = Color.web(Look.PANEL);
    /** The width of one, for numbers and other text. */
    private static final double LETTER = width();
    private static final Font BOLD = Font.font("Menlo", FontWeight.BOLD, 13);

    private final List<Column> titles;
    private final Consumer<Object> onHeading;
    private final Tooltip whole = new Tooltip();
    private List<Row> rows = List.of();
    /** Null for none. */
    private Cells last;
    private String message = "";
    private int first;
    private double wheel;

    /** @param onHeading gets the key of a heading that was clicked */
    TableCanvas(List<Column> titles, Consumer<Object> onHeading) {
        super(titles.stream().mapToDouble(Column::usual).toArray(), titles.stream().mapToDouble(Column::least).toArray());
        this.titles = titles;
        this.onHeading = onHeading;
        setOnScroll(e -> {
            wheel -= e.getDeltaY() / ROW;
            int by = (int) wheel;
            wheel -= by;
            scroll(first + by);
        });
        setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && rowAt(e) instanceof Heading h) {
                onHeading.accept(h.key);
            }
        });
        addEventHandler(MouseEvent.MOUSE_MOVED, e -> {
            if (rowAt(e) instanceof Heading) {
                setCursor(Cursor.HAND);
            }
            String cut = cut(e);
            whole.setText(cut);
            if (cut.isEmpty()) {
                Tooltip.uninstall(this, whole);
            } else {
                Tooltip.install(this, whole);
            }
        });
    }

    /**
     * @param newLast stays at the bottom, or null for none
     * @param text    in the middle if there are no rows
     */
    void show(List<Row> newRows, Cells newLast, String text) {
        if (!newRows.equals(rows) || !Objects.equals(newLast, last) || !text.equals(message)) {
            rows = newRows;
            last = newLast;
            message = text;
            redraw();
        }
    }

    /** Runs once per screen refresh. */
    void frame() {
        if (isShown() && takeRedraw()) {
            scroll(first);
            draw();
            takeRedraw();
        }
    }

    private static double width() {
        Text t = new Text("0".repeat(100));
        t.setFont(NUMBERS);
        return t.getLayoutBounds().getWidth() / 100;
    }

    private int room() {
        return Math.max(1, visibleRows() - (last == null ? 0 : 1));
    }

    private void scroll(int to) {
        int next = Math.clamp(to, 0, Math.max(0, rows.size() - room()));
        if (next != first) {
            first = next;
            redraw();
        }
    }

    private Row rowAt(MouseEvent e) {
        int i = (int) Math.floor((e.getY() - HEADER) / ROW);
        return i < 0 || i >= room() || first + i >= rows.size() ? null : rows.get(first + i);
    }

    /** The whole text under the mouse if it does not fit, or empty. */
    private String cut(MouseEvent e) {
        if (rowAt(e) instanceof Cells row) {
            for (int c = 0; c < titles.size(); c++) {
                if (e.getX() >= columns().left(c) && e.getX() < columns().right(c)) {
                    String text = row.cells.get(c).text;
                    return fit(text, c).equals(text) ? "" : text;
                }
            }
        }
        return "";
    }

    /** All letters of this font are equally wide. */
    private String fit(String text, int column) {
        if (titles.get(column).isNumber) {
            // A number without its end would be wrong, so it gets narrower instead.
            return text;
        }
        int most = (int) ((columns().right(column) - columns().left(column) - 2 * PAD + 1) / LETTER);
        return text.length() <= most ? text : text.substring(0, Math.max(0, most - 1)).stripTrailing() + "…";
    }

    private void draw() {
        GraphicsContext g = graphics();
        double w = getWidth();
        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, getHeight());
        g.setTextBaseline(VPos.CENTER);
        for (int c = 0; c < titles.size(); c++) {
            column(LABELS, MUTED, align(c), titles.get(c).title, c, HEADER / 2);
        }
        header();
        for (int i = 0; i < room() && first + i < rows.size(); i++) {
            double y = HEADER + i * ROW;
            switch (rows.get(first + i)) {
                case Heading h -> {
                    g.setFill(HEADING);
                    g.fillRect(0, y, w, ROW);
                    arrow(h.open, y + ROW / 2);
                    text(g, LABELS, TEXT, TextAlignment.LEFT, h.text, PAD + 16, y + ROW / 2, w - 2 * PAD - 16);
                }
                case Cells row -> cells(row, y, NUMBERS);
            }
        }
        if (rows.isEmpty()) {
            WrappedText.draw(g, message, MUTED, BACKGROUND, w, getHeight());
        } else {
            scrollBar(first, room(), rows.size());
        }
        if (last != null) {
            // On the bottom edge, and not below the last row, so that it never moves.
            double y = HEADER + Math.max(1, visibleRows() - 1) * ROW;
            g.setFill(HEADING);
            g.fillRect(0, y, w, getHeight() - y);
            cells(last, y, BOLD);
            g.setStroke(THUMB);
            g.strokeLine(0, y - 0.5, w, y - 0.5);
        }
    }

    /** Points down at the rows of an open group. */
    private void arrow(boolean open, double middle) {
        graphics().setFill(MUTED);
        if (open) {
            graphics().fillPolygon(new double[]{PAD, PAD + 9, PAD + 4.5}, new double[]{middle - 3, middle - 3, middle + 3}, 3);
        } else {
            graphics().fillPolygon(new double[]{PAD + 1.5, PAD + 1.5, PAD + 7.5}, new double[]{middle - 4.5, middle + 4.5, middle}, 3);
        }
    }

    private void cells(Cells row, double y, Font font) {
        GraphicsContext g = graphics();
        for (int c = 0; c < titles.size(); c++) {
            Cell cell = row.cells.get(c);
            if (cell.behind != null) {
                // One pixel short, so neighboring rows of the same color stay separate.
                g.setFill(cell.behind);
                g.fillRect(columns().left(c), y, columns().right(c) - columns().left(c), ROW - 1);
            }
            column(font, cell.color, align(c), fit(cell.text, c), c, y + ROW / 2);
        }
    }

    private TextAlignment align(int column) {
        return titles.get(column).isNumber ? TextAlignment.RIGHT : TextAlignment.LEFT;
    }
}
