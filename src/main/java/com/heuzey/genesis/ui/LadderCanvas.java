package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.ladder.Profit;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.Session;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Draws the ladder: Buy Orders, Bid Size, Price, Ask Size, Sell Orders, P/L. */
final class LadderCanvas extends Region {

    static final double ROW = 21;
    private static final double HEADER = 26;
    private static final double PAD = 10;
    /** Right edge of each column, as a share of the width. */
    private static final double[] EDGES = {0.22, 0.37, 0.52, 0.67, 0.88, 1};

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
    private static final Color AVERAGE = Color.web("#f2cc60");
    /** Faint, so the sizes and prices under it stay readable. */
    private static final Color AVERAGE_ROW = Color.web("#f2cc60", 0.22);
    private static final Font TAG = Font.font("System", FontWeight.BOLD, 9);

    private static final Color GHOST_BLOCKED = Color.web("#6e7681");
    private static final Color MISFIT = Color.web("#f0883e");
    private static final Color FLASH = Color.web("#f0883e", 0.35);
    /** Width of the x at the right end of an order bubble. */
    private static final double CLOSE = 24;

    /**
     * A preview of an order that has not been sent.
     *
     * @param shares negative for a sell, and 0 if the order is blocked
     * @param price  where it would fill
     */
    record Ghost(Side side, int row, String label, boolean blocked, long shares, long price) {
    }

    private final Canvas canvas = new Canvas();
    private boolean redraw = true;

    LadderCanvas() {
        getChildren().add(canvas);
        setMinSize(360, 120);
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

    /** The side a click at this point trades, or null outside the two size columns. */
    Side sizeColumn(double x) {
        double at = x / getWidth();
        return at >= EDGES[0] && at < EDGES[1] ? Side.BUY : at >= EDGES[2] && at < EDGES[3] ? Side.SELL : null;
    }

    /** The side whose order bubbles are at this point, or null. */
    Side orderColumn(double x) {
        double at = x / getWidth();
        return at >= 0 && at < EDGES[0] ? Side.BUY : at >= EDGES[3] && at < EDGES[4] ? Side.SELL : null;
    }

    boolean onClose(double x) {
        double right = orderColumn(x) == Side.BUY ? getWidth() * EDGES[0] : getWidth() * EDGES[4];
        return x >= right - CLOSE;
    }

    List<Order> ordersAt(LadderGrid grid, List<Order> orders, Side side, int row) {
        return orders.stream().filter(o -> o.side() == side && o.price() > 0 && grid.indexOf(rowOf(grid, o)) == row).toList();
    }

    /** A resting limit goes in the row that counts its size: bids round down and asks up when zoomed out. */
    private static long rowOf(LadderGrid grid, Order o) {
        if (!o.type().startsWith("LMT")) {
            return grid.rowOf(o.price());
        }
        return o.side() == Side.BUY ? grid.bidRow(o.price()) : grid.askRow(o.price());
    }

    /**
     * @param position used to mark orders that no longer fit it, or null if unknown
     * @param flash   row to light up, or -1
     * @param ghost   the preview, or null
     * @param dragged ID of the order being dragged, or null
     * @param top     null if there is no quote
     * @param hover   row under the mouse, or -1
     * @param message shown instead of prices while there are none
     */
    void draw(LadderGrid grid, Depth depth, Top top, List<Order> orders, Position position, Session session, int hover,
              int flash, Ghost ghost, String dragged, String message) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        double buyEnd = Math.floor(w * EDGES[0]);
        double bidEnd = Math.floor(w * EDGES[1]);
        double priceEnd = Math.floor(w * EDGES[2]);
        double askEnd = Math.floor(w * EDGES[3]);
        double sellEnd = Math.floor(w * EDGES[4]);

        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, h);
        g.setTextBaseline(VPos.CENTER);
        if (grid.placed()) {
            rows(g, grid, depth, top, hover, w, buyEnd, bidEnd, priceEnd, askEnd);
            boolean held = position != null && position.shares().signum() != 0;
            boolean preview = position != null && ghost != null && ghost.shares() != 0;
            if (held || preview) {
                profit(g, grid, position, preview ? ghost : null, sellEnd, w);
            }
            if (held) {
                average(g, grid, top, position, bidEnd, sellEnd, w);
            }
            if (flash >= 0) {
                g.setFill(FLASH);
                g.fillRect(0, HEADER + flash * ROW, w, ROW - 1);
            }
            bubbles(g, grid, orders, position, session, dragged, Side.BUY, 0, buyEnd);
            bubbles(g, grid, orders, position, session, dragged, Side.SELL, askEnd, sellEnd);
            if (ghost != null) {
                ghost(g, ghost, ghost.side() == Side.BUY ? 0 : askEnd, ghost.side() == Side.BUY ? buyEnd : sellEnd);
            }
        }
        if (!message.isEmpty()) {
            WrappedText.draw(g, message, MUTED, Color.web("#0d1117", 0.85), w, h);
            g.setTextBaseline(VPos.CENTER);
        }

        g.setFill(BACKGROUND);
        g.fillRect(0, 0, w, HEADER);
        header(g, "BUY ORDERS", 0, buyEnd);
        header(g, "BID SIZE", buyEnd, bidEnd);
        header(g, "PRICE", bidEnd, priceEnd);
        header(g, "ASK SIZE", priceEnd, askEnd);
        header(g, "SELL ORDERS", askEnd, sellEnd);
        header(g, position != null && ghost != null && ghost.shares() != 0 ? "IF FILLED" : "P/L", sellEnd, w);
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

    /**
     * What the whole position would have made or lost at each price.
     *
     * @param ghost an order to count as filled, or null. The colors are then paler, as for the preview itself.
     */
    private static void profit(GraphicsContext g, LadderGrid grid, Position position, Ghost ghost, double from, double to) {
        for (int i = 0; i < grid.rows() && grid.priceAt(i) > 0; i++) {
            BigDecimal value = ghost == null ? Profit.open(position, grid.priceAt(i))
                    : Profit.ifFilled(position, ghost.shares(), ghost.price(), grid.priceAt(i));
            if (value.signum() != 0) {
                Color color = value.signum() > 0 ? BID_BEST : ASK_BEST;
                g.setFill(ghost == null ? color : color.deriveColor(0, 1, 1, 0.6));
                g.fillRect(from, HEADER + i * ROW, to - from, ROW - 1);
            }
            text(g, NUMBERS, value.signum() == 0 ? TEXT : BRIGHT, TextAlignment.RIGHT,
                    money(value), to - PAD, HEADER + (i + 0.5) * ROW, to - from - PAD - 2);
        }
    }

    /** Highlights the row of the average cost. */
    private static void average(GraphicsContext g, LadderGrid grid, Top top, Position position, double bidEnd, double from, double to) {
        long index = grid.indexOf(grid.rowOf(Px.of(position.averagePrice())));
        // Beside the price if there is room for both, otherwise at the left edge.
        boolean roomy = (EDGES[2] - EDGES[1]) * to >= 112;
        double tag = roomy ? bidEnd + 4 : 4;
        if (index >= 0 && index < grid.rows()) {
            double y = HEADER + index * ROW;
            g.setFill(AVERAGE_ROW);
            g.fillRect(0, y, from, ROW - 1);
            boolean onMarket = roomy && top != null && top.last() > 0 && grid.indexOf(grid.rowOf(top.last())) == index;
            text(g, TAG, onMarket ? BRIGHT : AVERAGE, TextAlignment.LEFT, "AVG", tag, y + ROW / 2, 24);
        } else {
            // Off screen: point toward it from the nearest edge.
            boolean above = index < 0;
            text(g, TAG, AVERAGE, TextAlignment.LEFT, above ? "▲AVG" : "▼AVG", tag,
                    HEADER + (above ? 0.5 : grid.rows() - 0.5) * ROW, 29);
        }
    }

    /** With cents, until the number gets too long for them to matter. */
    static String money(BigDecimal value) {
        int decimals = value.abs().compareTo(BigDecimal.valueOf(10_000)) < 0 ? 2 : 0;
        BigDecimal rounded = value.setScale(decimals, RoundingMode.HALF_UP);
        return rounded.signum() == 0 ? "0.00" : String.format(Locale.US, "%+,." + decimals + "f", rounded);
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

    private static void ghost(GraphicsContext g, Ghost ghost, double from, double to) {
        double y = HEADER + ghost.row() * ROW + 1.5;
        Color color = ghost.blocked() ? GHOST_BLOCKED : ghost.side() == Side.BUY ? BID_BEST : ASK_BEST;
        g.setFill(BACKGROUND);
        g.fillRoundRect(from + 4, y, to - from - 8, ROW - 4, 14, 14);
        g.setFill(color.deriveColor(0, 1, 1, 0.45));
        g.fillRoundRect(from + 4, y, to - from - 8, ROW - 4, 14, 14);
        g.setStroke(color);
        g.setLineDashes(4, 3);
        g.strokeRoundRect(from + 4.5, y + 0.5, to - from - 9, ROW - 5, 14, 14);
        g.setLineDashes();
        double middle = (from + to) / 2;
        text(g, LABELS, ghost.blocked() ? MUTED : BRIGHT, TextAlignment.CENTER, ghost.label(), middle, y + (ROW - 4) / 2, to - from - 16);
        if (ghost.blocked()) {
            g.setStroke(MUTED);
            g.strokeLine(from + 12, y + (ROW - 4) / 2, to - 12, y + (ROW - 4) / 2);
        }
    }

    private void bubbles(GraphicsContext g, LadderGrid grid, List<Order> orders, Position position, Session session, String dragged,
                         Side side, double from, double to) {
        Map<Long, List<Order>> byRow = new LinkedHashMap<>();
        int above = 0;
        int below = 0;
        for (Order o : orders) {
            if (o.side() != side || o.price() <= 0) {
                continue;
            }
            long row = rowOf(grid, o);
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
            g.setGlobalAlpha(here.stream().anyMatch(o -> o.id().equals(dragged) || o.id().startsWith("new-")) ? 0.45 : 1);
            // Outlined while it waits for another order, filled once it is working.
            if (here.stream().allMatch(Order::waiting)) {
                g.setStroke(color);
                g.strokeRoundRect(from + 4.5, y + 0.5, to - from - 9, ROW - 5, 14, 14);
            } else {
                g.setFill(color);
                g.fillRoundRect(from + 4, y, to - from - 8, ROW - 4, 14, 14);
            }
            text(g, LABELS, BRIGHT, TextAlignment.CENTER, label(here, session), (from + to - CLOSE + 8) / 2, y + (ROW - 4) / 2,
                    to - from - CLOSE - 12);
            text(g, LABELS, BRIGHT, TextAlignment.CENTER, "✕", to - CLOSE / 2 - 2, y + (ROW - 4) / 2, CLOSE);
            if (position != null && here.stream().anyMatch(o -> !OrderRules.fits(o, position))) {
                g.setStroke(MISFIT);
                g.setLineWidth(2);
                g.strokeRoundRect(from + 5, y + 1, to - from - 10, ROW - 6, 14, 14);
                g.setLineWidth(1);
            }
            g.setGlobalAlpha(1);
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
    static String label(List<Order> orders, Session session) {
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
        return verb + " " + shares + " " + o.type() + (o.extended() ? " EXT" : session != Session.REGULAR && !o.waiting() ? " WAITS FOR OPEN" : "");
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
