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

/**
 * A table for the blotter and the scanner: rows that can be in groups, which open and close with a click, and a last row that
 * is always there. A row can have a Cancel button at its end, or do something when it is clicked.
 */
final class TableCanvas extends ColumnCanvas {

    /**
     * @param usual its width beside the others
     * @param least the narrowest that stays readable
     */
    record Column(String title, boolean isNumber, double usual, double least) {
    }

    record Cell(String text, Color color) {
        static Cell of(String text) {
            return new Cell(text, TEXT);
        }

        static Cell muted(String text) {
            return new Cell(text, MUTED);
        }

        /** Green for a gain, red for a loss. */
        static Cell money(BigDecimal n) {
            if (n == null) {
                return muted("–");
            }
            int side = n.setScale(2, RoundingMode.HALF_UP).signum();
            return side == 0 ? of(Look.money(n)) : new Cell(Look.money(n), side > 0 ? GREEN : RED);
        }
    }

    sealed interface Row {
    }

    /**
     * @param cancels what the Cancel button at the end of the row is for, or null if it has none
     * @param opens   what a click on the row is for, or null if that does nothing
     */
    record Cells(List<Cell> cells, String cancels, String opens) implements Row {
        Cells(List<Cell> cells) {
            this(cells, null, null);
        }

        Cells(List<Cell> cells, String cancels) {
            this(cells, cancels, null);
        }
    }

    /** @param key tells which one was clicked */
    record Heading(Object key, String text, boolean open) implements Row {
    }

    static final Color GREEN = Color.web(Look.GOOD);
    static final Color RED = Color.web(Look.BAD);
    private static final Color HEADING = Color.web(Look.PANEL);
    /** The width of one, for numbers and other text. */
    private static final double LETTER = width();
    /** The Cancel button, and what is right of it, where the scroll bar can be. */
    private static final double BUTTON = 54;
    private static final double AFTER = 9;
    private static final Color POINTED_AT = Color.web(Look.LIVE);
    /** Rows move by themselves. A click this soon after was still meant for what was there before. */
    private static final long REACTION = 500_000_000L;
    private static final Font BOLD = Font.font("Menlo", FontWeight.BOLD, 13);

    private final List<Column> titles;
    private final Consumer<Object> onHeading;
    private final Consumer<String> onCancel;
    private Consumer<String> onOpen = row -> {
    };
    private final Tooltip whole = new Tooltip();
    private List<Row> rows = List.of();
    /** Null for none. */
    private Cells last;
    private String message = "";
    private int first;
    private double wheel;
    private double mouseX = -1;
    private double mouseY = -1;
    /** What the button is for on which the mouse went down, or null. */
    private String pressed;
    /** The same for a row that a click opens. */
    private String pressedRow;
    private int pressedSlot;
    /** What was on screen until the rows moved. */
    private List<Row> earlier = List.of();
    private int earlierFirst;
    private long movedAt;

    /**
     * @param onHeading gets the key of a heading that was clicked
     * @param onCancel  gets what a Cancel button that was clicked is for
     */
    TableCanvas(List<Column> titles, Consumer<Object> onHeading, Consumer<String> onCancel) {
        super(titles.stream().mapToDouble(Column::usual).toArray(), titles.stream().mapToDouble(Column::least).toArray());
        this.titles = titles;
        this.onHeading = onHeading;
        this.onCancel = onCancel;
        movedByUser();
        setOnScroll(e -> {
            wheel -= e.getDeltaY() / ROW;
            int by = (int) wheel;
            wheel -= by;
            scroll(first + by);
            movedByUser();
        });
        setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && rowAt(e) instanceof Heading h) {
                onHeading.accept(h.key);
                movedByUser();
            }
        });
        addEventHandler(MouseEvent.MOUSE_PRESSED, e -> {
            boolean justMoved = System.nanoTime() - movedAt < REACTION;
            List<Row> meant = justMoved ? earlier : rows;
            int top = justMoved ? earlierFirst : first;
            boolean isPrimary = e.getButton() == MouseButton.PRIMARY;
            pressed = isPrimary ? cancels(meant, top, e.getX(), e.getY()) : null;
            pressedRow = isPrimary ? opens(meant, top, e.getY()) : null;
            pressedSlot = slot(e.getY());
        });
        addEventHandler(MouseEvent.MOUSE_RELEASED, e -> {
            if (pressed != null && isOnButton(e.getX()) && slot(e.getY()) == pressedSlot) {
                onCancel.accept(pressed);
            }
            if (pressedRow != null && slot(e.getY()) == pressedSlot) {
                onOpen.accept(pressedRow);
            }
            pressed = null;
            pressedRow = null;
        });
        addEventHandler(MouseEvent.MOUSE_EXITED, e -> point(-1, -1));
        addEventHandler(MouseEvent.MOUSE_MOVED, e -> {
            point(e.getX(), e.getY());
            boolean isOnButton = pointed() != null;
            if (isOnButton || rowAt(e) instanceof Heading || pointedRow() != null) {
                setCursor(Cursor.HAND);
            }
            String cut = isOnButton ? "" : cut(e);
            whole.setText(cut);
            if (cut.isEmpty()) {
                Tooltip.uninstall(this, whole);
            } else {
                Tooltip.install(this, whole);
            }
        });
    }

    /** @param open gets what a row that was clicked is for */
    TableCanvas onOpen(Consumer<String> open) {
        onOpen = open;
        return this;
    }

    /** What a row is about. As long as that stays the same, the row has not moved. */
    private static Object subject(Row row) {
        return switch (row) {
            case Heading h -> h.key;
            case Cells c -> c.opens != null ? c.opens : c.cancels != null ? c.cancels : c;
        };
    }

    private static boolean haveMoved(List<Row> before, List<Row> now) {
        return !before.stream().map(TableCanvas::subject).toList().equals(now.stream().map(TableCanvas::subject).toList());
    }

    /**
     * @param newLast stays at the bottom, or null for none
     * @param text    in the middle if there are no rows
     */
    void show(List<Row> newRows, Cells newLast, String text) {
        if (!newRows.equals(rows) || !Objects.equals(newLast, last) || !text.equals(message)) {
            if (haveMoved(rows, newRows)) {
                earlier = rows;
                earlierFirst = first;
                movedAt = System.nanoTime();
            }
            rows = newRows;
            last = newLast;
            message = text;
            scroll(first);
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

    /** Whoever moves the rows knows what is where now. */
    private void movedByUser() {
        movedAt = System.nanoTime() - REACTION;
    }

    private static int slot(double y) {
        return (int) Math.floor((y - HEADER) / ROW);
    }

    private Row rowAt(MouseEvent e) {
        return row(rows, first, e.getY());
    }

    /** @param top the first that is on screen */
    private Row row(List<Row> all, int top, double y) {
        int i = slot(y);
        return i < 0 || i >= room() || top + i >= all.size() ? null : all.get(top + i);
    }

    /** The left edge of the Cancel buttons. */
    private double button() {
        return getWidth() - AFTER - BUTTON;
    }

    private boolean isOnButton(double x) {
        return x >= button() && x < button() + BUTTON;
    }

    /** What the button at this place is for, or null if there is none. */
    private String cancels(List<Row> all, int top, double x, double y) {
        return isOnButton(x) && row(all, top, y) instanceof Cells c ? c.cancels : null;
    }

    /** What a click on the row at this height is for, or null. */
    private String opens(List<Row> all, int top, double y) {
        return row(all, top, y) instanceof Cells c ? c.opens : null;
    }

    private String pointedRow() {
        return mouseX < 0 ? null : opens(rows, first, mouseY);
    }

    /** What the button under the mouse is for, or null. */
    private String pointed() {
        return cancels(rows, first, mouseX, mouseY);
    }

    private void point(double x, double y) {
        String before = pointed();
        String rowBefore = pointedRow();
        mouseX = x;
        mouseY = y;
        if (!Objects.equals(before, pointed()) || !Objects.equals(rowBefore, pointedRow())) {
            redraw();
        }
    }

    /** The whole text under the mouse if it does not fit, or empty. */
    private String cut(MouseEvent e) {
        if (rowAt(e) instanceof Cells row) {
            for (int c = 0; c < titles.size(); c++) {
                if (e.getX() >= columns().left(c) && e.getX() < columns().right(c)) {
                    String text = row.cells.get(c).text;
                    return fit(row, c).equals(text) ? "" : text;
                }
            }
        }
        return "";
    }

    /** All letters of this font are equally wide. */
    private String fit(Cells row, int column) {
        String text = row.cells.get(column).text;
        if (titles.get(column).isNumber) {
            // A number without its end would be wrong, so it gets narrower instead.
            return text;
        }
        double end = row.cancels != null && column == titles.size() - 1 ? button() - AFTER : columns().right(column) - PAD;
        int most = (int) ((end - columns().left(column) - PAD + 1) / LETTER);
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
                case Cells row -> {
                    if (row.opens != null && row.opens.equals(pointedRow())) {
                        g.setFill(HEADING);
                        g.fillRect(0, y, w, ROW);
                    }
                    cells(row, y, NUMBERS);
                }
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
        for (int c = 0; c < titles.size(); c++) {
            column(font, row.cells.get(c).color, align(c), fit(row, c), c, y + ROW / 2);
        }
        if (row.cancels != null) {
            button(row.cancels.equals(pointed()), y);
        }
    }

    private void button(boolean isPointedAt, double y) {
        GraphicsContext g = graphics();
        g.setFill(isPointedAt ? POINTED_AT : SELL);
        g.fillRoundRect(button(), y + 2, BUTTON, ROW - 4, 6, 6);
        text(g, LABELS, BRIGHT, TextAlignment.CENTER, "Cancel", button() + BUTTON / 2, y + ROW / 2, BUTTON);
    }

    private TextAlignment align(int column) {
        return titles.get(column).isNumber ? TextAlignment.RIGHT : TextAlignment.LEFT;
    }
}
