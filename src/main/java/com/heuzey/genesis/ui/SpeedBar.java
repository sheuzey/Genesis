package com.heuzey.genesis.ui;

import com.heuzey.genesis.tape.TapeModel.Flow;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.TextAlignment;

import java.util.Locale;

/** How fast the stock trades, and how much of that was bought and sold. It always has the same height, so the tape never moves. */
final class SpeedBar extends Region {

    /** In seconds. The speed has to react soon, and the shares need enough trades to say something. */
    static final int SPEED = 10;
    static final int SHARES = 30;
    private static final double HEIGHT = 22;
    private static final double SPEED_WIDTH = 92;
    private static final double EDGE = 14;

    private final Canvas canvas = new Canvas();
    private Flow speed;
    private Flow shares;

    SpeedBar() {
        getChildren().add(canvas);
        Look.fixHeight(this, HEIGHT);
        Tooltip.install(this, new Tooltip("Trades per second over the last " + SPEED + " seconds, and the shares of the last " + SHARES
                + " seconds:\nbought at the ask or above it (green), and sold at the bid or below it (red).\nTrades between the two, and late reports, have no side."));
    }

    /**
     * @param speed  of the last {@link #SPEED} seconds, or null to show nothing
     * @param shares of the last {@link #SHARES} seconds
     */
    void show(Flow speed, Flow shares) {
        if (speed == null ? this.speed != null : !speed.equals(this.speed) || !shares.equals(this.shares)) {
            this.speed = speed;
            this.shares = shares;
            draw();
        }
    }

    static String speed(long trades) {
        double each = (double) trades / SPEED;
        return String.format(Locale.US, each < 10 ? "%.1f / sec" : "%,.0f / sec", each);
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    private void draw() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = canvas.getWidth();
        g.clearRect(0, 0, w, HEIGHT);
        if (speed == null || w < 2 * SPEED_WIDTH) {
            return;
        }
        g.setTextBaseline(VPos.CENTER);
        double middle = HEIGHT / 2 - 1;
        RowCanvas.text(g, RowCanvas.LABELS, speed.trades() == 0 ? RowCanvas.MUTED : RowCanvas.BRIGHT, TextAlignment.LEFT, speed(speed.trades()), EDGE, middle, SPEED_WIDTH - 6);
        double from = EDGE + SPEED_WIDTH;
        double width = w - from - EDGE;
        boolean none = shares.bought().signum() == 0 && shares.sold().signum() == 0;
        g.setFill(none ? Color.web(Look.LINE) : RowCanvas.SELL);
        g.fillRect(from, 2, width, HEIGHT - 6);
        if (none) {
            return;
        }
        g.setFill(RowCanvas.BUY);
        g.fillRect(from, 2, Math.round(width * shares.boughtPart()), HEIGHT - 6);
        RowCanvas.text(g, RowCanvas.LABELS, RowCanvas.BRIGHT, TextAlignment.LEFT, Look.brief(shares.bought().longValue()) + " bought", from + 6, middle, width / 2 - 8);
        RowCanvas.text(g, RowCanvas.LABELS, RowCanvas.BRIGHT, TextAlignment.RIGHT, Look.brief(shares.sold().longValue()) + " sold", from + width - 6, middle, width / 2 - 8);
    }
}
