package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.Session;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The top line of the ladder: which orders it sends, the session, short selling, and the zoom. */
final class TitleBar {

    private final Label mode = Look.badge();
    private final Label session = Look.badge();
    private final Label borrow = Look.badge();
    private final Label restricted = Look.badge();
    private final Label status = new Label("Scrolled");
    private final Label step = new Label();
    private final Button zoomIn = new Button("+");
    private final Button zoomOut = new Button("−");
    private final ToggleButton shares = new ToggleButton("Volume");
    private final FlowBar bar;

    /**
     * @param zoom   gets 1 for larger price steps and -1 for smaller ones
     * @param volume shows or hides that column, or null on a feed that cannot fill it
     */
    TitleBar(IntConsumer zoom, Runnable center, Consumer<Boolean> volume) {
        Label title = new Label("Ladder");
        title.getStyleClass().add(Styles.TEXT_BOLD);
        title.setMinWidth(Region.USE_PREF_SIZE);
        borrow.setTooltip(new Tooltip("Whether Schwab lends this stock for short sales. The rate is for a year."));
        restricted.setTooltip(new Tooltip("Short sale restriction: the exchanges only take short sales with a limit above the bid"));
        // Always takes up its space, because the ladder must not move when it appears.
        status.setVisible(false);
        status.getStyleClass().add(Styles.TEXT_MUTED);
        step.getStyleClass().add(Styles.TEXT_MUTED);
        step.setMinWidth(Region.USE_PREF_SIZE);
        Button middle = new Button("Center");
        Look.small(zoomIn, zoomOut, middle);
        zoomIn.setTooltip(new Tooltip("Zoom in: smaller price steps"));
        zoomOut.setTooltip(new Tooltip("Zoom out: larger price steps"));
        middle.setTooltip(new Tooltip("Center the market price and go back to one-cent rows"));
        zoomIn.setOnAction(e -> zoom.accept(-1));
        zoomOut.setOnAction(e -> zoom.accept(1));
        middle.setOnAction(e -> center.run());
        HBox view = new HBox(8, step, zoomOut, zoomIn, middle);
        if (volume != null) {
            Look.small(shares);
            shares.setTooltip(new Tooltip("Show or hide the shares that traded today at each price"));
            shares.setOnAction(e -> volume.accept(shares.isSelected()));
            view.getChildren().addFirst(shares);
        }
        view.setAlignment(Pos.CENTER_LEFT);
        bar = new FlowBar(7, new Insets(8, 14, 8, 14)).left(title, mode, session, borrow, restricted, status).right(view);
    }

    FlowBar view() {
        return bar;
    }

    void mode(OrderManager orders, boolean live) {
        if (live) {
            Look.paint(mode, "LIVE ORDERS", Look.LIVE, Look.BRIGHT);
        } else if (orders.canTrade()) {
            Look.paint(mode, "SIM ORDERS", Look.AMBER_SHADE, Look.AMBER);
        } else {
            Look.paint(mode, "VIEW ONLY", Look.LINE, Look.MUTED);
        }
    }

    void volume(boolean shown) {
        shares.setSelected(shown);
    }

    void zoom(LadderGrid grid) {
        zoomIn.setDisable(!grid.canZoom(-1));
        zoomOut.setDisable(!grid.canZoom(1));
        step.setText("$" + Px.format(grid.increment()));
    }

    void scrolled(boolean on) {
        status.setVisible(on);
    }

    void session(Session now) {
        boolean fills = now == Session.REGULAR;
        Look.paint(session, now.label(), fills ? Look.GOOD_SHADE : Look.LINE,
                fills ? Look.GOOD : now.fills(Hours.EXT) ? "#58a6ff" : Look.WARNING);
    }

    /** @param s null while nothing is known */
    void shorting(boolean loaded, Shorting s) {
        if (!loaded || s == null || s.borrow() == Borrow.UNKNOWN) {
            Look.paint(borrow, loaded ? "BORROW ?" : "", Look.LINE, Look.MUTED);
        } else if (s.borrow() == Borrow.EASY) {
            Look.paint(borrow, "EASY TO BORROW", Look.GOOD_SHADE, Look.GOOD);
        } else if (s.borrow() == Borrow.HARD) {
            Look.paint(borrow, "HARD TO BORROW" + (s.rate() == null ? "" : " " + s.rate().toPlainString() + "%"), Look.AMBER_SHADE, Look.AMBER);
        } else {
            Look.paint(borrow, "NOT AVAILABLE TO BORROW", Look.BAD_SHADE, Look.BAD);
        }
        Look.paint(restricted, s != null && Boolean.TRUE.equals(s.restricted()) ? "SSR" : "", Look.BAD_SHADE, Look.BAD);
    }
}
