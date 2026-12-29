package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.Halt.Mark;
import com.heuzey.genesis.feed.Px;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Says above the ladder that the stock is halted, why, and when and where it can reopen. It is not there at other times. */
final class HaltBar {

    /** As high as this many rows of the ladder, so that it can take their place. */
    static final int ROWS = 2;
    /** How long it says that trading resumed. */
    private static final Duration AFTER = Duration.ofSeconds(10);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(FeedInfo.MARKET);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US).withZone(FeedInfo.MARKET);

    /**
     * @param state  the word in the badge
     * @param when   about the reopening
     * @param prices the range, or what is known instead
     */
    record Words(String state, String reason, String when, String prices, String since) {

        static Words of(Halt h, Instant now) {
            if (!h.isOn()) {
                return new Words("TRADING", "Trading resumed", since(h.since(), now), "", "");
            }
            boolean collecting = h.phase() == Halt.Phase.QUOTING && !h.volatility();
            String reason = h.reason().isEmpty() ? "Trading is halted" : h.reason();
            return new Words(h.volatility() ? "PAUSED" : collecting ? "REOPENING" : "HALTED", reason, when(h, collecting, now), prices(h),
                    h.since() == null ? "" : since(h.since(), now) + (h.extensions() == 0 ? "" : ", extended " + (h.extensions() == 1 ? "once" : h.extensions() + " times")));
        }

        private static String since(Instant at, Instant now) {
            return "Since " + (at.isAfter(now.minus(Duration.ofHours(12))) ? TIME : DAY).format(at);
        }

        private static String when(Halt h, boolean collecting, Instant now) {
            if (h.earliest() == null) {
                return collecting ? "Orders come in, trading is next" : "No reopening time yet";
            }
            long seconds = Math.ceilDiv(Duration.between(now, h.earliest()).toMillis(), 1000);
            return seconds <= 0 ? "Can reopen any moment" : String.format(Locale.US, "Reopens in %d:%02d or later", seconds / 60, seconds % 60);
        }

        private static String prices(Halt h) {
            if (h.price(Mark.REOPEN_LOW) > 0) {
                return "Can reopen from " + Px.format(h.price(Mark.REOPEN_LOW)) + " to " + Px.format(h.price(Mark.REOPEN_HIGH))
                        + (h.extensions() == 0 || h.exact() ? "" : ", or now further on one side");
            }
            if (h.price(Mark.LIMIT_UP) > 0) {
                return "Limits before the pause: " + Px.format(h.price(Mark.LIMIT_DOWN)) + " to " + Px.format(h.price(Mark.LIMIT_UP));
            }
            if (h.price(Mark.REFERENCE) > 0) {
                return "Reference price of the reopening: " + Px.format(h.price(Mark.REFERENCE));
            }
            return h.since() == null ? "Schwab says so. No details have come" : "No price range is given for this kind of halt";
        }
    }

    private final Label state = Look.badge();
    private final Label reason = line(Look.BRIGHT, true);
    private final Label when = line(Look.HALT, true);
    private final Label prices = line(Look.TEXT, false);
    private final Label since = line(Look.MUTED, false);
    private final Tooltip whole = new Tooltip();
    private final VBox bar;

    HaltBar() {
        when.setMinWidth(Region.USE_PREF_SIZE);
        since.setMinWidth(Region.USE_PREF_SIZE);
        bar = new VBox(2, row(state, reason, when), row(prices, since));
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(0, 14, 0, 14));
        Look.fixHeight(bar, ROWS * RowCanvas.ROW);
        bar.setVisible(false);
        bar.managedProperty().bind(bar.visibleProperty());
        Tooltip.install(bar, whole);
    }

    private static Label line(String color, boolean strong) {
        Label l = new Label();
        l.setStyle(Look.textFill(color) + "-fx-font-size: 12;" + (strong ? "-fx-font-weight: bold;" : ""));
        l.setMinWidth(0);
        return l;
    }

    /** The last one sits at the right edge. The one before it gives way if there is no room. */
    private static HBox row(Label... labels) {
        Label stretched = labels[labels.length - 2];
        stretched.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(stretched, Priority.ALWAYS);
        HBox row = new HBox(8, labels);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    VBox view() {
        return bar;
    }

    /** @param h null while nothing is known */
    void show(Halt h, Instant now) {
        boolean over = h != null && !h.isOn() && bar.isVisible() && now.isBefore(h.since().plus(AFTER));
        boolean on = h != null && h.isOn() || over;
        if (on) {
            Words w = Words.of(h, now);
            Look.paint(state, w.state, over ? Look.GOOD : Look.HALT, Look.BACKGROUND);
            when.setStyle(when.getStyle().replace(over ? Look.HALT : Look.GOOD, over ? Look.GOOD : Look.HALT));
            reason.setText(w.reason);
            when.setText(w.when);
            prices.setText(w.prices);
            since.setText(w.since);
            whole.setText(String.join("\n", w.reason, w.when, w.prices, w.since).strip());
            bar.setStyle("-fx-background-color: " + (over ? Look.GOOD_SHADE : Look.HALT_SHADE) + ";");
        }
        bar.setVisible(on);
    }
}
