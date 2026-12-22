package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.LadderGrid;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Draws the ladder: Buy Orders, Bid Size, Price, Ask Size, Sell Orders. */
final class LadderCanvas extends Region {

    static final double ROW = 21;
    private static final double HEADER = 26;
    private static final double PAD = 10;
    /** Right edge of each column, as a share of the width. */
    private static final double[] EDGES = {0.25, 0.42, 0.58, 0.75, 1};

    private static final Color BACKGROUND = Color.web("#0d1117");
    private static final Color LINE = Color.web("#21262d");
    private static final Color GRID = Color.web("#161b22");
    private static final Color MUTED = Color.web("#8b949e");
    private static final Color TEXT = Color.web("#c9d1d9");
    private static final Color BRIGHT = Color.web("#ffffff");
    private static final Color PRICE = Color.web("#161b22");
    private static final Color MARKET = Color.web("#6e7681");
    private static final Color HOVER = Color.web("#ffffff", 0.06);
    private static final Color BID_CELL = Color.web("#0f1f17");
    private static final Color BID_BAR = Color.web("#1a4d2a");
    private static final Color BID_BEST = Color.web("#176f2c");
    private static final Color ASK_CELL = Color.web("#231416");
    private static final Color ASK_BAR = Color.web("#5c1f22");
    private static final Color ASK_BEST = Color.web("#a02020");

    private static final Font NUMBERS = Font.font("Menlo", 13);
    private static final Font STRONG = Font.font("Menlo", FontWeight.BOLD, 13);
    private static final Font LABELS = Font.font("System", FontWeight.SEMI_BOLD, 11);
    private static final Font MESSAGE = Font.font("System", 14);

    private final Canvas canvas = new Canvas();
    private boolean redraw = true;

    LadderCanvas() {
        getChildren().add(canvas);
        setMinSize(420, 120);
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        redraw = true;
    }

    boolean takeRedraw() {
        boolean r = redraw;
        redraw = false;
        return r;
    }

    int visibleRows() {
        return Math.max(1, (int) ((getHeight() - HEADER) / ROW));
    }

    /** The row under a point, or -1. */
    int rowAt(double y) {
        int row = (int) Math.floor((y - HEADER) / ROW);
        return row >= 0 && row < visibleRows() ? row : -1;
    }

    /**
     * @param top     null if there is no quote
     * @param hover   row under the mouse, or -1
     * @param message shown instead of prices while there are none
     */
    void draw(LadderGrid grid, Depth depth, Top top, List<Order> orders, int hover, String message) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        double buyEnd = Math.floor(w * EDGES[0]);
        double bidEnd = Math.floor(w * EDGES[1]);
        double priceEnd = Math.floor(w * EDGES[2]);
        double askEnd = Math.floor(w * EDGES[3]);

        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, h);
        g.setTextBaseline(VPos.CENTER);
        if (grid.placed()) {
            rows(g, grid, depth, top, hover, w, buyEnd, bidEnd, priceEnd, askEnd);
            bubbles(g, grid, orders, Side.BUY, 0, buyEnd);
            bubbles(g, grid, orders, Side.SELL, askEnd, w);
        }
        if (!message.isEmpty()) {
            g.setFill(Color.web("#0d1117", 0.85));
            g.fillRect(0, h / 2 - 24, w, 48);
            text(g, MESSAGE, MUTED, TextAlignment.CENTER, message, w / 2, h / 2, w - 2 * PAD);
        }

        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, HEADER);
        header(g, "BUY ORDERS", 0, buyEnd);
        header(g, "BID SIZE", buyEnd, bidEnd);
        header(g, "PRICE", bidEnd, priceEnd);
        header(g, "ASK SIZE", priceEnd, askEnd);
        header(g, "SELL ORDERS", askEnd, w);
        g.setStroke(LINE);
        g.strokeLine(0, HEADER - 0.5, w, HEADER - 0.5);
    }

    private void rows(GraphicsContext g, LadderGrid grid, Depth depth, Top top, int hover, double w,
                      double buyEnd, double bidEnd, double priceEnd, double askEnd) {
        int count = grid.rows();
        long first = grid.priceAt(0) / grid.increment();
        long largest = 1;
        for (int i = 0; i < count; i++) {
            largest = Math.max(largest, Math.max(depth.bid(first - i), depth.ask(first - i)));
        }
        long bestBid = top == null || top.bid() == 0 ? Long.MIN_VALUE : grid.bidRow(top.bid());
        long bestAsk = top == null || top.ask() == 0 ? Long.MIN_VALUE : grid.askRow(top.ask());
        long market = top == null || top.last() == 0 ? Long.MIN_VALUE : grid.rowOf(top.last());

        for (int i = 0; i < count; i++) {
            long row = first - i;
            if (row <= 0) {
                break;
            }
            double y = HEADER + i * ROW;
            double mid = y + ROW / 2;
            size(g, depth.bid(row), largest, row == bestBid, buyEnd, bidEnd, y, BID_CELL, BID_BAR, BID_BEST);
            size(g, depth.ask(row), largest, row == bestAsk, priceEnd, askEnd, y, ASK_CELL, ASK_BAR, ASK_BEST);

            g.setFill(row == market ? MARKET : PRICE);
            g.fillRect(bidEnd, y, priceEnd - bidEnd, ROW - 1);
            text(g, row == market ? STRONG : NUMBERS, row == market ? BRIGHT : TEXT, TextAlignment.CENTER,
                    Px.format(row * grid.increment()), (bidEnd + priceEnd) / 2, mid, priceEnd - bidEnd - 6);
            if (i == hover) {
                g.setFill(HOVER);
                g.fillRect(0, y, w, ROW - 1);
            }
            g.setStroke(GRID);
            g.strokeLine(0, y + ROW - 0.5, buyEnd, y + ROW - 0.5);
            g.strokeLine(askEnd, y + ROW - 0.5, w, y + ROW - 0.5);
        }
    }

    /** Bars grow from the price column outward, so both sides read the same way. */
    private static void size(GraphicsContext g, long size, long largest, boolean best, double from, double to, double y,
                             Color cell, Color bar, Color bestBar) {
        g.setFill(cell);
        g.fillRect(from, y, to - from, ROW - 1);
        if (size > 0) {
            double length = Math.max(2, (to - from) * size / largest);
            g.setFill(best ? bestBar : bar);
            boolean bid = cell == BID_CELL;
            g.fillRect(bid ? to - length : from, y, length, ROW - 1);
            text(g, best ? STRONG : NUMBERS, best ? BRIGHT : TEXT, bid ? TextAlignment.RIGHT : TextAlignment.LEFT,
                    String.format(Locale.US, "%,d", size), bid ? to - PAD : from + PAD, y + ROW / 2, to - from - PAD);
        }
    }

    private void bubbles(GraphicsContext g, LadderGrid grid, List<Order> orders, Side side, double from, double to) {
        Map<Long, List<Order>> byRow = new LinkedHashMap<>();
        int above = 0;
        int below = 0;
        for (Order o : orders) {
            if (o.side() != side || o.price() <= 0) {
                continue;
            }
            long row = grid.rowOf(o.price());
            long index = grid.indexOf(row);
            if (index < 0) {
                above++;
            } else if (index >= grid.rows()) {
                below++;
            } else {
                byRow.computeIfAbsent(index, r -> new java.util.ArrayList<>()).add(o);
            }
        }
        Color color = side == Side.BUY ? BID_BEST : ASK_BEST;
        byRow.forEach((index, here) -> {
            double y = HEADER + index * ROW + 1.5;
            // Outlined while it waits for another order, filled once it is working.
            if (here.stream().allMatch(Order::waiting)) {
                g.setStroke(color);
                g.strokeRoundRect(from + 4.5, y + 0.5, to - from - 9, ROW - 5, 14, 14);
            } else {
                g.setFill(color);
                g.fillRoundRect(from + 4, y, to - from - 8, ROW - 4, 14, 14);
            }
            text(g, LABELS, BRIGHT, TextAlignment.CENTER, label(here), (from + to) / 2, y + (ROW - 4) / 2, to - from - 16);
        });
        if (above > 0) {
            text(g, LABELS, MUTED, TextAlignment.CENTER, "▲ " + above + " above", (from + to) / 2, HEADER + ROW / 2, to - from);
        }
        if (below > 0) {
            text(g, LABELS, MUTED, TextAlignment.CENTER, "▼ " + below + " below", (from + to) / 2,
                    HEADER + (grid.rows() - 0.5) * ROW, to - from);
        }
    }

    /** Such as "BUY +100 LMT EXT", or a count and total when several orders share a row. */
    static String label(List<Order> orders) {
        String sign = orders.getFirst().side() == Side.BUY ? "+" : "-";
        BigDecimal total = orders.stream().map(Order::remaining).reduce(BigDecimal.ZERO, BigDecimal::add);
        String shares = sign + total.stripTrailingZeros().toPlainString();
        if (orders.size() > 1) {
            return orders.size() + " ORDERS " + shares;
        }
        Order o = orders.getFirst();
        String verb = switch (o.instruction()) {
            case "SELL_SHORT" -> "SHORT";
            case "BUY_TO_COVER" -> "COVER";
            default -> o.instruction().replace('_', ' ');
        };
        return verb + " " + shares + " " + o.type() + (o.extended() ? " EXT" : "");
    }

    private static void header(GraphicsContext g, String s, double from, double to) {
        text(g, LABELS, MUTED, TextAlignment.CENTER, s, (from + to) / 2, HEADER / 2, to - from - 4);
    }

    private static void text(GraphicsContext g, Font font, Color color, TextAlignment align, String s, double x, double y, double most) {
        g.setFont(font);
        g.setFill(color);
        g.setTextAlign(align);
        g.fillText(s, x, y, Math.max(1, most));
    }
}
