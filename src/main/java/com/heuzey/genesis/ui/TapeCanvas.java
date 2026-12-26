package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeRow;
import com.heuzey.genesis.tape.TapeScroll;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.text.TextAlignment;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Draws the visible part of the tape, newest trade first. */
final class TapeCanvas extends ColumnCanvas {

    private static final Color AMBER = Color.web(Look.AMBER);
    private static final Color GAP = Color.web(Look.AMBER_SHADE);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(FeedInfo.MARKET);

    private static final int TIME_COLUMN = 0;
    private static final int PRICE_COLUMN = 1;
    private static final int SIZE_COLUMN = 2;

    private final DecimalFormat sizes = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.US));

    TapeCanvas() {
        super(new double[]{150, 120, 120}, new double[]{118, 70, 70});
        setMinHeight(120);
    }

    void draw(TapeModel model, TapeScroll scroll, String emptyMessage) {
        GraphicsContext g = graphics();
        double w = getWidth();
        double h = getHeight();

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
                        + TIME.format(row.gapEnd()) + ": trades may be missing", PAD, mid, w - 2 * PAD);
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
            column(NUMBERS, color, TextAlignment.LEFT, TIME.format(row.time()), TIME_COLUMN, mid);
            column(NUMBERS, color, TextAlignment.RIGHT, Px.format(row.price()), PRICE_COLUMN, mid);
            column(NUMBERS, color, TextAlignment.RIGHT, sizes.format(row.size()), SIZE_COLUMN, mid);
            if (row.cancelled()) {
                g.setStroke(MUTED);
                g.strokeLine(PAD, Math.floor(mid) + 0.5, w - PAD, Math.floor(mid) + 0.5);
            }
        }

        column(LABELS, MUTED, TextAlignment.LEFT, "TIME (ET)", TIME_COLUMN, HEADER / 2);
        column(LABELS, MUTED, TextAlignment.RIGHT, "PRICE", PRICE_COLUMN, HEADER / 2);
        column(LABELS, MUTED, TextAlignment.RIGHT, "SIZE", SIZE_COLUMN, HEADER / 2);
        header();

        if (count == 0) {
            WrappedText.draw(g, emptyMessage, MUTED, BACKGROUND, w, h);
        } else {
            scrollBar(count - 1 - first, visible, count);
        }
    }
}
