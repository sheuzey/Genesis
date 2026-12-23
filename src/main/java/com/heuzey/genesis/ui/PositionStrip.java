package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Snapshot;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.Profit;
import com.heuzey.genesis.orders.OrderManager;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

/** The position below the ladder. Every part has a fixed size, so its height depends on the width alone and not on what it says. */
final class PositionStrip {

    private static final String SHORT = "#d2a8ff";

    private final Label shares = new Label();
    private final Label average = new Label();
    private final Label open = new Label();
    private final Label day = new Label();
    private final Label note = new Label();
    private final FlowBar bar;

    PositionStrip() {
        note.setWrapText(true);
        note.setMinWidth(0);
        note.setPrefWidth(225);
        note.setMaxWidth(Double.MAX_VALUE);
        Look.fixHeight(note, 42);
        bar = new FlowBar(12, new Insets(8, 14, 8, 14)).left(cell("POSITION", shares), cell("AVG PRICE", average),
                cell("OPEN P/L", open), cell("DAY P/L", day)).stretch(note);
        bar.setStyle("-fx-border-color: " + Look.LINE + " transparent transparent transparent;");
    }

    private static VBox cell(String name, Label value) {
        Label label = new Label(name);
        label.setStyle("-fx-font-size: 10; -fx-font-weight: bold; " + Look.textFill(Look.MUTED));
        value.setStyle("-fx-font-family: Menlo; -fx-font-size: 13;");
        VBox box = new VBox(2, label, value);
        box.setMinWidth(104);
        box.setPrefWidth(104);
        box.setMaxWidth(104);
        return box;
    }

    FlowBar view() {
        return bar;
    }

    /** For when no symbol is loaded. */
    void clear() {
        unknown("");
    }

    /** @param top the newest quote, or null */
    void show(OrderManager orders, Top top) {
        Snapshot snapshot = orders.account();
        if (snapshot == null) {
            unknown("Position unknown: " + orders.accountUnknown());
            return;
        }
        Position p = snapshot.position();
        int side = p.shares().signum();
        show(shares, side == 0 ? "Flat" : (side < 0 ? "SHORT " : "") + number(p.shares()), side < 0 ? SHORT : Look.TEXT);
        show(average, side == 0 ? "–" : Px.format(Px.of(p.averagePrice())), Look.TEXT);
        money(open, side == 0 || top == null || top.last() == 0 ? null : Profit.open(p, top.last()));
        money(day, p.dayGain());
        List<String> warnings = orders.warnings();
        long unpriced = snapshot.orders().stream().filter(o -> o.price() <= 0).count();
        if (!warnings.isEmpty()) {
            note(String.join("\n", warnings), Look.WARNING);
        } else {
            note(unpriced == 0 ? "" : unpriced + " working without a price", Look.MUTED);
        }
    }

    private void unknown(String why) {
        for (Label l : List.of(shares, average, open, day)) {
            show(l, "–", Look.TEXT);
        }
        note(why, Look.MUTED);
    }

    private void note(String text, String color) {
        note.setText(text);
        note.setStyle(Look.textFill(color) + "-fx-font-size: 11;" + (color.equals(Look.WARNING) ? "-fx-font-weight: bold;" : ""));
    }

    private static void money(Label label, BigDecimal value) {
        if (value == null) {
            show(label, "–", Look.TEXT);
            return;
        }
        BigDecimal cents = value.setScale(2, RoundingMode.HALF_UP);
        show(label, String.format(Locale.US, "%+,.2f", cents), cents.signum() > 0 ? Look.GOOD : cents.signum() < 0 ? Look.BAD : Look.TEXT);
    }

    private static String number(BigDecimal n) {
        BigDecimal s = n.stripTrailingZeros();
        return String.format(Locale.US, "%,." + Math.max(0, s.scale()) + "f", s);
    }

    private static void show(Label label, String text, String color) {
        label.setText(text);
        label.setStyle("-fx-font-family: Menlo; -fx-font-size: 13; " + Look.textFill(color));
    }
}
