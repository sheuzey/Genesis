package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.orders.OrderManager.Tone;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** The colors and small pieces of styling that several views share. */
final class Look {

    static final String BACKGROUND = "#0d1117";
    static final String PANEL = "#161b22";
    static final String LINE = "#21262d";
    static final String BORDER = "#30363d";
    static final String MUTED = "#8b949e";
    static final String TEXT = "#c9d1d9";
    static final String BRIGHT = "#ffffff";

    /** Behind white text: buying and gains, selling and losses. */
    static final String BUY = "#176f2c";
    static final String SELL = "#a02020";

    /** Text on the dark background, and the shades that go behind it in a badge. */
    static final String GOOD = "#3fb950";
    static final String GOOD_SHADE = "#12261e";
    static final String BAD = "#f85149";
    static final String BAD_SHADE = "#2d1517";
    static final String AMBER = "#d29922";
    static final String AMBER_SHADE = "#2d2410";
    static final String WARNING = "#f0883e";

    /** All about a halt. No other color on the ladder is like it. */
    static final String HALT = "#39c5cf";
    static final String HALT_SHADE = "#0d2b30";

    /** Prices of today and the day before, such as the high of pre-market. */
    static final String KEY_LEVEL = "#79c0ff";
    /** A level that Genesis found in the candles. */
    static final String PIVOT = "#c9d147";

    /** Real orders. */
    static final String LIVE = "#da3633";

    /** Around each line of order controls. */
    static final Insets ROW_PADDING = new Insets(6, 14, 4, 14);

    static final String NO_SYMBOL = "Type a symbol, then press Return or Tab";

    private Look() {
    }

    static String color(Tone tone) {
        return switch (tone) {
            case INFO -> TEXT;
            case GOOD -> GOOD;
            case BAD -> BAD;
        };
    }

    static String textFill(String color) {
        return "-fx-text-fill: " + color + ";";
    }

    /** Small buttons that never shrink and never take the keyboard. */
    static void small(ButtonBase... buttons) {
        for (ButtonBase b : buttons) {
            b.getStyleClass().add(Styles.SMALL);
            b.setFocusTraversable(false);
            b.setMinWidth(Region.USE_PREF_SIZE);
        }
    }

    static void menu(MenuButton b) {
        small(b);
        // The theme has no small size for this kind of button.
        b.setStyle("-fx-font-size: 11; -fx-padding: 0 2 0 0;");
    }

    /** A line drawing for a button. */
    static SVGPath icon(String shape, double thickness) {
        SVGPath icon = new SVGPath();
        icon.setContent(shape);
        icon.setFill(null);
        icon.setStroke(Color.web(TEXT));
        icon.setStrokeWidth(thickness);
        return icon;
    }

    /** With thousands separators, such as 1,250. */
    static String shares(BigDecimal n) {
        BigDecimal s = n.stripTrailingZeros();
        return String.format(Locale.US, "%,." + Math.max(0, s.scale()) + "f", s);
    }

    /** In few letters, such as 950, 12.5K or 8.2M. */
    static String brief(long n) {
        long size = Math.abs(n);
        if (size < 1_000) {
            return Long.toString(n);
        }
        // A number that would round up to 1,000 of its unit takes the next one.
        String[] units = {"K", "M", "B", "T"};
        double value = n / 1_000.0;
        int unit = 0;
        while (Math.abs(value) >= 999.5 && unit < units.length - 1) {
            value /= 1_000;
            unit++;
        }
        return String.format(Locale.US, Math.abs(value) < 99.95 ? "%.1f%s" : "%.0f%s", value, units[unit]);
    }

    /** With a sign, such as +1,250.00. */
    static String money(BigDecimal n) {
        BigDecimal cents = n.setScale(2, RoundingMode.HALF_UP);
        return String.format(Locale.US, cents.signum() == 0 ? "%,.2f" : "%+,.2f", cents.signum() == 0 ? BigDecimal.ZERO : cents);
    }

    /** A text that wraps and is never cut. */
    static Label text(String text, String color) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        l.setStyle(textFill(color));
        return l;
    }

    /** Puts a small window in the middle of a large one, near its top and on the same screen. */
    static void place(Stage small, Window over) {
        small.setX(over.getX() + (over.getWidth() - small.getWidth()) / 2);
        Rectangle2D screen = Screen.getScreensForRectangle(over.getX(), over.getY(), over.getWidth(), over.getHeight()).stream().findFirst()
                .orElseGet(Screen::getPrimary).getVisualBounds();
        small.setY(Math.max(screen.getMinY(), Math.min(over.getY() + 60, screen.getMaxY() - small.getHeight())));
    }

    static void fixHeight(Region r, double height) {
        r.setMinHeight(height);
        r.setPrefHeight(height);
        r.setMaxHeight(height);
    }

    /** A rounded label. It takes no space until {@link #paint} gives it a text. */
    static Label badge() {
        Label badge = new Label();
        badge.setPadding(new Insets(2, 8, 2, 8));
        badge.setMinWidth(Region.USE_PREF_SIZE);
        badge.managedProperty().bind(badge.visibleProperty());
        badge.setVisible(false);
        return badge;
    }

    static void paint(Label badge, String text, String background, String color) {
        badge.setText(text);
        badge.setStyle("-fx-background-radius: 10; -fx-font-size: 11; -fx-font-weight: bold;"
                + "-fx-background-color: " + background + ";" + textFill(color));
        badge.setVisible(!text.isEmpty());
    }
}
