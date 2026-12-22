package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeRow;
import com.heuzey.genesis.tape.TapeScroll;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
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
import java.util.Map;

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
    private static final Color GREEN = Color.web("#3fb950");
    private static final Color RED = Color.web("#f85149");
    private static final Color AMBER = Color.web("#d29922");
    private static final Color GAP = Color.web("#2d2410");
    private static final Color THUMB = Color.web("#30363d");

    private static final Font NUMBERS = Font.font("Menlo", 13);
    private static final Font LABELS = Font.font("System", FontWeight.SEMI_BOLD, 11);
    private static final Font MESSAGE = Font.font("System", 14);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(FeedInfo.MARKET);
    private static final Map<String, String> EXCHANGES = Map.ofEntries(
            Map.entry("A", "NYSE AMER"), Map.entry("B", "NSDQ BX"), Map.entry("C", "NYSE NATL"), Map.entry("D", "OFF-EXCH"),
            Map.entry("H", "MIAX"), Map.entry("J", "EDGA"), Map.entry("K", "EDGX"), Map.entry("L", "LTSE"),
            Map.entry("M", "NYSE TX"), Map.entry("N", "NYSE"), Map.entry("P", "ARCA"), Map.entry("Q", "NASDAQ"),
            Map.entry("T", "NASDAQ"), Map.entry("U", "MEMX"), Map.entry("V", "IEX"), Map.entry("X", "NSDQ PSX"),
            Map.entry("Y", "BYX"), Map.entry("Z", "BZX"));

    private final Canvas canvas = new Canvas();
    private final DecimalFormat sizes = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.US));
    private boolean resized = true;

    TapeCanvas() {
        getChildren().add(canvas);
        setMinSize(320, 120);
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        resized = true;
    }

    /** True once after each resize, when the canvas is blank and must be drawn again. */
    boolean takeResized() {
        boolean r = resized;
        resized = false;
        return r;
    }

    int visibleRows() {
        return Math.max(1, (int) ((getHeight() - HEADER) / ROW));
    }

    void draw(TapeModel model, TapeScroll scroll, String emptyMessage) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        double time = PAD;
        double price = Math.max(200, w * 0.42);
        double size = Math.max(290, w * 0.62);
        double exchange = size + 28;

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
            if ((first - i) % 2 == 1) {
                g.setFill(STRIPE);
                g.fillRect(0, y, w, ROW);
            }
            Color color = row.cancelled() ? MUTED : switch (row.side()) {
                case BUY -> GREEN;
                case SELL -> RED;
                case NEUTRAL -> TEXT;
            };
            text(g, NUMBERS, MUTED, TextAlignment.LEFT, TIME.format(row.time()), time, mid);
            text(g, NUMBERS, color, TextAlignment.RIGHT, price(row.price()), price, mid);
            text(g, NUMBERS, color, TextAlignment.RIGHT, sizes.format(row.size()), size, mid);
            text(g, NUMBERS, MUTED, TextAlignment.LEFT, EXCHANGES.getOrDefault(row.exchange(), row.exchange()), exchange, mid);
            String mark = ((row.extended() ? "EXT " : "")
                    + (row.cancelled() ? "CANCELLED" : row.corrected() ? "CORRECTED" : "")).strip();
            if (!mark.isEmpty()) {
                text(g, LABELS, AMBER, TextAlignment.RIGHT, mark, w - PAD, mid);
            }
            if (row.cancelled()) {
                g.setStroke(MUTED);
                g.strokeLine(time, Math.floor(mid) + 0.5, exchange - 20, Math.floor(mid) + 0.5);
            }
        }

        text(g, LABELS, MUTED, TextAlignment.LEFT, "TIME (ET)", time, HEADER / 2);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "PRICE", price, HEADER / 2);
        text(g, LABELS, MUTED, TextAlignment.RIGHT, "SIZE", size, HEADER / 2);
        text(g, LABELS, MUTED, TextAlignment.LEFT, "EXCHANGE", exchange, HEADER / 2);
        g.setStroke(LINE);
        g.strokeLine(0, HEADER - 0.5, w, HEADER - 0.5);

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
