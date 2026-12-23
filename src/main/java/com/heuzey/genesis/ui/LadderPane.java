package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.ladder.MarketState;
import com.heuzey.genesis.ladder.Profit;
import com.heuzey.genesis.orders.Decision;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Intent;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.orders.Session;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The price ladder for the active symbol, and the controls that go with it. */
public final class LadderPane extends BorderPane {

    private static final String GAIN = "#3fb950";
    private static final String LOSS = "#f85149";
    private static final String SHORT = "#d2a8ff";
    private static final String PLAIN = "#c9d1d9";
    private static final String MUTED = "#8b949e";
    private static final String WARNING = "#f0883e";
    private static final Insets ROW_PADDING = new Insets(6, 14, 4, 14);
    private static final int QUANTITY_STEP = 200;
    /** The most the quantity box has room for. */
    private static final long MOST_SHARES = 999_999;
    private static final long FLASH = 450_000_000L;

    /** What the mouse button went down on. */
    private sealed interface Press {
    }

    private record CellPress(Side side, int row, long price, boolean control, Decision shown) implements Press {
    }

    private record ClosePress(Side side, int row, List<Order> orders) implements Press {
    }

    private record DragPress(Order order, int row) implements Press {
    }

    /** Something waiting for Send. {@code decision} is null for Flatten and Reverse. */
    private record Question(String text, Decision decision, Runnable action) {
    }

    /** The buttons that trade at the current quote, in screen order. A null quote means a market order. */
    private enum Quick {
        JOIN_BID("Join Bid", Side.BUY, Intent.Quote.BID, "Buy limit at the bid"),
        BUY_ASK("Buy Ask", Side.BUY, Intent.Quote.ASK, "Buy limit at the ask"),
        BUY_MARKET("Buy MKT", Side.BUY, null, "Buy at market, REG only"),
        SELL_MARKET("Sell MKT", Side.SELL, null, "Sell at market, REG only"),
        SELL_BID("Sell Bid", Side.SELL, Intent.Quote.BID, "Sell limit at the bid"),
        JOIN_ASK("Join Ask", Side.SELL, Intent.Quote.ASK, "Sell limit at the ask");

        final String text;
        final Side side;
        final Intent.Quote quote;
        final String help;

        Quick(String text, Side side, Intent.Quote quote, String help) {
            this.text = text;
            this.side = side;
            this.quote = quote;
            this.help = help;
        }

        /** Where the order would trade or rest: a market order takes the other side's quote. */
        boolean atBid() {
            return quote == null ? side == Side.SELL : quote == Intent.Quote.BID;
        }
    }

    private final DepthFeed feed;
    private OrderManager orders;
    private boolean live;
    private final Label mode = badge();
    private final LadderCanvas canvas = new LadderCanvas();
    private final LadderGrid grid = new LadderGrid();
    private final Depth depth = new Depth();
    private final Label status = new Label();
    private final Label step = new Label();
    private final Label sessionBadge = badge();
    private final Label borrowBadge = badge();
    private final Label restrictedBadge = badge();
    private final Button zoomIn = new Button("+");
    private final Button zoomOut = new Button("−");
    private final Button center = new Button("Center");

    private final TextField quantity = new TextField("100");
    private final ToggleButton regular = new ToggleButton("REG");
    private final ToggleButton extended = new ToggleButton("EXT");
    private final ToggleButton autoSend = new ToggleButton("Auto Send: off");
    private final Map<Quick, Button> quick = new EnumMap<>(Quick.class);
    private final Button flatten = new Button("Flatten");
    private final Button reverse = new Button("Reverse");
    private final Label message = new Label();
    private final Button send = new Button("Send");
    private final Button dismiss = new Button("Don't send");
    private final Button checked = new Button("It does not exist");

    private final Label shares = new Label();
    private final Label average = new Label();
    private final Label open = new Label();
    private final Label day = new Label();
    private final Label note = new Label();
    private final LatencyWindow drawTimes = new LatencyWindow(1_000);

    private String symbol;
    private MarketState market = new MarketState();
    private long drawnMarket = -1;
    private long drawnOrders = -1;
    private Session session;
    private long nextStrip;
    private double wheel;
    private boolean dirty = true;

    private int hoverRow = -1;
    private double hoverX = -1;
    private boolean control;
    /** The order button under the mouse, or null. */
    private Quick hovered;
    private Press press;
    private Question question;
    /** Why the last click did nothing. Shown for a few seconds, or until there is newer news. */
    private String hint = "";
    private long hintUntil;
    private OrderManager.Notice seen;
    private int flashRow = -1;
    private long flashUntil;
    private long selectorFlashUntil;

    public LadderPane(SymbolContext context, DepthFeed feed, OrderManager orders) {
        this.feed = feed;
        this.orders = orders;
        VBox top = new VBox(titleBar());
        if (orders.canTrade()) {
            top.getChildren().addAll(orderBar(), quickBar(), actionBar(), messageBar());
        }
        setTop(top);
        setCenter(canvas);
        setBottom(positionStrip());
        zoomButtons();
        mouse();
        context.onChange(this::load);
    }

    // Layout

    private FlowBar titleBar() {
        Label title = new Label("Ladder");
        title.getStyleClass().add(Styles.TEXT_BOLD);
        title.setMinWidth(Region.USE_PREF_SIZE);
        mode();
        // Always takes up its space, because the ladder must not move when it appears.
        status.setText("Scrolled");
        status.setVisible(false);
        status.getStyleClass().add(Styles.TEXT_MUTED);
        step.getStyleClass().add(Styles.TEXT_MUTED);
        step.setMinWidth(Region.USE_PREF_SIZE);
        small(zoomIn, zoomOut, center);
        zoomIn.setTooltip(new Tooltip("Zoom in: smaller price steps"));
        zoomOut.setTooltip(new Tooltip("Zoom out: larger price steps"));
        zoomIn.setOnAction(e -> zoom(-1));
        zoomOut.setOnAction(e -> zoom(1));
        center.setOnAction(e -> center());
        center.setTooltip(new Tooltip("Center the market price and go back to one-cent rows"));
        HBox view = new HBox(8, step, zoomOut, zoomIn, center);
        view.setAlignment(Pos.CENTER_LEFT);
        return new FlowBar(7, new Insets(8, 14, 8, 14)).left(title, mode, sessionBadge, borrowBadge, restrictedBadge, status).right(view);
    }

    private void mode() {
        if (live) {
            paint(mode, "LIVE ORDERS", "#da3633", "#ffffff");
        } else if (orders.canTrade()) {
            paint(mode, "SIM ORDERS", "#2d2410", "#d29922");
        } else {
            paint(mode, "VIEW ONLY", "#21262d", MUTED);
        }
    }

    /** Switches between simulated and real orders. Nothing half done carries over, and Auto Send goes off. */
    void trade(OrderManager next, boolean real) {
        orders.unload();
        orders = next;
        live = real;
        autoSend.setSelected(false);
        press = null;
        question = null;
        hint = "";
        drawnOrders = -1;
        nextStrip = 0;
        dirty = true;
        mode();
        if (symbol != null) {
            orders.load(symbol, market);
        }
    }

    private FlowBar orderBar() {
        quantity.setPrefColumnCount(5);
        quantity.getStyleClass().add(Styles.SMALL);
        quantity.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().matches("\\d{0,6}") ? c : null));
        Button up = arrow("▲", QUANTITY_STEP);
        Button down = arrow("▼", -QUANTITY_STEP);
        quantity.textProperty().addListener((o, before, now) -> {
            up.setDisable(quantity() + QUANTITY_STEP > MOST_SHARES);
            down.setDisable(quantity() == 0);
            dirty = true;
        });
        HBox box = new HBox(2, new Label("Qty "), quantity, new VBox(1, up, down));
        box.setAlignment(Pos.CENTER_LEFT);
        FlowBar bar = row().left(box);
        for (int preset : new int[]{100, 300, 500, 1_000, 2_000}) {
            Button b = new Button(preset < 1_000 ? String.valueOf(preset) : preset / 1_000 + "k");
            small(b);
            b.setOnAction(e -> quantity.setText(String.valueOf(preset)));
            bar.left(b);
        }
        ToggleGroup hours = new ToggleGroup();
        for (ToggleButton b : List.of(regular, extended)) {
            b.setToggleGroup(hours);
            small(b);
            b.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
                // One of the two is always on.
                if (b.isSelected()) {
                    e.consume();
                }
            });
        }
        regular.getStyleClass().add(Styles.LEFT_PILL);
        extended.getStyleClass().add(Styles.RIGHT_PILL);
        regular.setTooltip(new Tooltip("Regular hours only"));
        extended.setTooltip(new Tooltip("Pre-market, regular and after-hours, today"));
        regular.setSelected(true);
        hours.selectedToggleProperty().addListener((o, before, now) -> {
            dirty = true;
            marketButtons();
            if (now == extended && question != null && question.decision != null
                    && question.decision.request().type() == OrderRequest.Type.MARKET) {
                question = null;
                hint("Not sent: choose REG for market orders");
            }
        });
        small(autoSend);
        autoSend.setTooltip(new Tooltip("When off, every order asks first"));
        autoSend.selectedProperty().addListener((o, before, on) -> {
            autoSend.setText(on ? "Auto Send: ON" : "Auto Send: off");
            autoSend.setStyle(on ? "-fx-background-color: #9e6a03; -fx-text-fill: white;" : "");
        });
        bar.right(new HBox(regular, extended), autoSend);
        bar.setStyle("-fx-border-color: #21262d transparent transparent transparent;");
        return bar;
    }

    /** One of the two small buttons beside the quantity. It stops at zero, where nothing can be sent. */
    private Button arrow(String text, int by) {
        Button b = new Button(text);
        b.setFocusTraversable(false);
        b.setStyle("-fx-font-size: 7; -fx-padding: 0; -fx-background-radius: 3; -fx-border-radius: 3;");
        b.setMinSize(20, 13);
        b.setPrefSize(20, 13);
        b.setMaxSize(20, 13);
        b.setTooltip(new Tooltip((by > 0 ? "Add " : "Take off ") + Math.abs(by) + " shares"));
        b.setOnAction(e -> quantity.setText(String.valueOf(Math.max(0, quantity() + by))));
        return b;
    }

    private EvenBar quickBar() {
        for (Quick q : Quick.values()) {
            Button b = new Button(q.text);
            small(b);
            b.setStyle("-fx-text-fill: white; -fx-background-color: " + (q.side == Side.BUY ? "#176f2c;" : "#a02020;"));
            b.setTooltip(new Tooltip(q.help));
            b.setMaxWidth(Double.MAX_VALUE);
            b.setOnAction(e -> trade(q));
            b.setOnMouseEntered(e -> hover(q));
            b.setOnMouseExited(e -> hover(null));
            quick.put(q, b);
        }
        return new EvenBar(ROW_PADDING, List.copyOf(quick.values()));
    }

    private void hover(Quick q) {
        hovered = q;
        dirty = true;
    }

    private FlowBar actionBar() {
        Button cancelBuys = new Button("Cancel buys");
        Button cancelAll = new Button("Cancel all");
        Button cancelSells = new Button("Cancel sells");
        small(flatten, reverse, cancelBuys, cancelAll, cancelSells);
        flatten.setTooltip(new Tooltip("Cancel all orders, then close the position"));
        reverse.setTooltip(new Tooltip("Flatten, then open the same size on the other side"));
        flatten.setOnAction(e -> ask(new Question((live ? "LIVE: " : "") + "Cancel all orders and close the position?", null, orders::flatten), false));
        reverse.setOnAction(e -> reverse());
        cancelBuys.setOnAction(e -> orders.cancelAll(Side.BUY));
        cancelAll.setOnAction(e -> orders.cancelAll(null));
        cancelSells.setOnAction(e -> orders.cancelAll(Side.SELL));
        return row().left(flatten, reverse).right(cancelBuys, cancelAll, cancelSells);
    }

    /** Always there and always the same height, because the ladder must not move when a message appears. */
    private HBox messageBar() {
        message.setMinWidth(0);
        message.setMaxWidth(Double.MAX_VALUE);
        message.setWrapText(true);
        HBox.setHgrow(message, Priority.ALWAYS);
        small(send, dismiss, checked);
        send.getStyleClass().add(Styles.ACCENT);
        send.setOnAction(e -> answer(true));
        dismiss.setOnAction(e -> answer(false));
        checked.setOnAction(e -> orders.confirmMissing());
        HBox bar = new HBox(6, message, checked, send, dismiss);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(ROW_PADDING);
        // Room for two lines, so a question keeps its price in a narrow ladder.
        fix(bar, 46);
        return bar;
    }

    /** Every part has a fixed size, so its height depends on the width alone and not on what it says. */
    private FlowBar positionStrip() {
        note.setWrapText(true);
        note.setMinWidth(0);
        note.setPrefWidth(225);
        note.setMaxWidth(Double.MAX_VALUE);
        fix(note, 42);
        FlowBar strip = new FlowBar(12, new Insets(8, 14, 8, 14)).left(cell("POSITION", shares), cell("AVG PRICE", average),
                cell("OPEN P/L", open), cell("DAY P/L", day)).stretch(note);
        strip.setStyle("-fx-border-color: #21262d transparent transparent transparent;");
        return strip;
    }

    private static FlowBar row() {
        return new FlowBar(6, ROW_PADDING);
    }

    private static void fix(Region r, double height) {
        r.setMinHeight(height);
        r.setPrefHeight(height);
        r.setMaxHeight(height);
    }

    private static void small(javafx.scene.control.ButtonBase... buttons) {
        for (javafx.scene.control.ButtonBase b : buttons) {
            b.getStyleClass().add(Styles.SMALL);
            b.setFocusTraversable(false);
            b.setMinWidth(Region.USE_PREF_SIZE);
        }
    }

    private static Label badge() {
        Label badge = new Label();
        badge.setPadding(new Insets(2, 8, 2, 8));
        badge.setMinWidth(Region.USE_PREF_SIZE);
        badge.managedProperty().bind(badge.visibleProperty());
        badge.setVisible(false);
        return badge;
    }

    private static void paint(Label badge, String text, String background, String color) {
        badge.setText(text);
        badge.setStyle("-fx-background-radius: 10; -fx-font-size: 11; -fx-font-weight: bold;"
                + "-fx-background-color: " + background + "; -fx-text-fill: " + color + ";");
        badge.setVisible(!text.isEmpty());
    }

    private static VBox cell(String name, Label value) {
        Label label = new Label(name);
        label.setStyle("-fx-font-size: 10; -fx-font-weight: bold; -fx-text-fill: #8b949e;");
        value.setStyle("-fx-font-family: Menlo; -fx-font-size: 13;");
        VBox box = new VBox(2, label, value);
        box.setMinWidth(104);
        box.setPrefWidth(104);
        box.setMaxWidth(104);
        return box;
    }

    // Symbol and view

    /** @param newSymbol null to show nothing */
    private void load(String newSymbol) {
        symbol = newSymbol;
        // A fresh mailbox: anything still arriving for the old symbol lands in the old one and is ignored.
        MarketState old = market;
        market = new MarketState();
        grid.reset();
        press = null;
        question = null;
        nextStrip = 0;
        dirty = true;
        if (newSymbol == null) {
            hint = "";
            orders.unload();
        } else {
            orders.load(newSymbol, market);
            feed.subscribe(newSymbol, market);
        }
        // The old one last, so loading the same symbol again keeps its subscription.
        feed.unsubscribe(old);
    }

    /** For when the window closes. */
    void close() {
        feed.unsubscribe(market);
        orders.close();
    }

    String busy() {
        return orders.busy();
    }

    private void zoom(int by) {
        grid.zoom(by);
        press = null;
        zoomButtons();
        dirty = true;
    }

    private void zoomButtons() {
        zoomIn.setDisable(!grid.canZoom(-1));
        zoomOut.setDisable(!grid.canZoom(1));
        step.setText("$" + Px.format(grid.increment()));
    }

    /** The Center button. Unlike the automatic centering, it also resets the zoom. */
    private void center() {
        long price = marketPrice(market.top());
        if (price > 0) {
            press = null;
            grid.resetZoom();
            grid.center(price);
            zoomButtons();
            dirty = true;
        }
    }

    /** The last trade. Before the first one, the middle of the quote, just to place the view. */
    private static long marketPrice(Top top) {
        if (top == null) {
            return 0;
        }
        return top.last() > 0 ? top.last() : top.bid() > 0 && top.ask() > 0 ? (top.bid() + top.ask()) / 2 : 0;
    }

    // Mouse

    private void mouse() {
        canvas.setOnScroll(e -> {
            wheel -= e.getDeltaY() / LadderCanvas.ROW;
            int rows = (int) wheel;
            wheel -= rows;
            if (rows != 0 && grid.placed()) {
                // The price under the mouse changes, so a click that began before this is off.
                press = null;
                grid.scroll(rows);
                dirty = true;
            }
        });
        canvas.setOnMouseMoved(this::track);
        canvas.setOnMouseDragged(this::track);
        canvas.setOnMouseExited(e -> {
            if (press == null) {
                hoverRow = -1;
                hoverX = -1;
                dirty = true;
            }
        });
        if (!orders.canTrade()) {
            return;
        }
        canvas.setOnMousePressed(e -> {
            track(e);
            press = isClick(e) ? pressed() : null;
            dirty = true;
        });
        canvas.setOnMouseReleased(e -> {
            track(e);
            Press p = press;
            press = null;
            dirty = true;
            if (p != null && isClick(e)) {
                released(p);
            }
        });
        // Holding or letting go of Control changes the preview even while the mouse stays still.
        sceneProperty().addListener((o, before, now) -> {
            if (now != null) {
                now.addEventFilter(KeyEvent.ANY, e -> {
                    if (e.getCode() == KeyCode.CONTROL) {
                        control = e.getEventType() == KeyEvent.KEY_PRESSED;
                        dirty = true;
                    } else if (e.getCode() == KeyCode.ESCAPE && e.getEventType() == KeyEvent.KEY_PRESSED) {
                        press = null;
                        answer(false);
                    }
                });
            }
        });
    }

    /** On a Mac, Control+click can be reported as the right button. A right click alone does nothing. */
    private static boolean isClick(MouseEvent e) {
        return e.getButton() == MouseButton.PRIMARY || e.getButton() == MouseButton.SECONDARY && e.isControlDown();
    }

    private void track(MouseEvent e) {
        int row = e.getX() < 0 || e.getX() >= canvas.getWidth() ? -1 : canvas.rowAt(e.getY());
        if (row != hoverRow || e.getX() != hoverX || control != e.isControlDown()) {
            hoverRow = row;
            hoverX = e.getX();
            control = e.isControlDown();
            dirty = true;
        }
    }

    private Press pressed() {
        if (!grid.placed() || hoverRow < 0) {
            return null;
        }
        Side column = canvas.orderColumn(hoverX);
        if (column != null) {
            List<Order> here = canvas.ordersAt(grid, orders.working(), column, hoverRow);
            if (here.isEmpty()) {
                return null;
            }
            if (canvas.onClose(hoverX)) {
                return new ClosePress(column, hoverRow, here);
            }
            if (here.size() > 1) {
                hint("Several orders share this row. Press x to cancel them all");
                return null;
            }
            return new DragPress(here.getFirst(), hoverRow);
        }
        Side side = canvas.sizeColumn(hoverX);
        if (side == null) {
            return null;
        }
        long price = grid.priceAt(hoverRow);
        return new CellPress(side, hoverRow, price, control, orders.decide(click(side, price, control)));
    }

    private void released(Press p) {
        long now = System.nanoTime();
        switch (p) {
            case CellPress c -> {
                if (hoverRow != c.row || canvas.sizeColumn(hoverX) != c.side) {
                    return;
                }
                if (!c.shown.allowed()) {
                    hint(c.shown.blocked());
                    flash(c.row);
                    return;
                }
                // The market may have moved since the button went down. Only the order that was shown may go out.
                place(c.shown, c.row, now);
            }
            case ClosePress x -> {
                if (hoverRow == x.row && canvas.orderColumn(hoverX) == x.side && canvas.onClose(hoverX)) {
                    orders.cancel(x.orders);
                }
            }
            case DragPress d -> {
                if (hoverRow < 0 || hoverRow == d.row) {
                    return;
                }
                Decision move = orders.decide(new Intent.Move(d.order.id(), grid.priceAt(hoverRow)));
                if (move.allowed()) {
                    place(move, hoverRow, now);
                } else {
                    hint(move.blocked());
                    flash(hoverRow);
                }
            }
        }
    }

    private Intent click(Side side, long price, boolean marketable) {
        return new Intent.Click(side, price, quantity(), hours(), marketable);
    }

    private Hours hours() {
        return extended.isSelected() ? Hours.EXT : Hours.REG;
    }

    private long quantity() {
        return quantity.getText().isEmpty() ? 0 : Long.parseLong(quantity.getText());
    }

    void hint(String text) {
        hint = text;
        hintUntil = System.nanoTime() + 6_000_000_000L;
        seen = orders.notice();
        nextStrip = 0;
    }

    private void flash(int row) {
        flashRow = row;
        flashUntil = System.nanoTime() + FLASH;
        dirty = true;
    }

    // Sending

    private void place(Decision shown, int row, long clickedAt) {
        Decision now = orders.decide(shown.intent());
        if (!shown.request().equals(now.request()) || !now.allowed()) {
            hint(now.allowed() ? "Not sent: the market moved" : "Not sent: " + now.blocked());
            flash(row);
            return;
        }
        String price = shown.request().price() > 0 ? " at " + Px.format(shown.request().price()) : "";
        String rate = "";
        if (now.mustConfirm()) {
            Shorting s = market.shorting();
            rate = "  Hard to borrow" + (s == null || s.rate() == null ? "" : ", " + s.rate().toPlainString() + "% a year");
        }
        Question q = new Question((live ? "LIVE: " : "") + (shown.intent() instanceof Intent.Move ? "Move " : "Send ") + shown.label() + price + "?" + rate, shown, null);
        if (autoSend.isSelected() && !now.mustConfirm()) {
            question = null;
            hint = "";
            orders.submit(shown, clickedAt);
        } else {
            ask(q, true);
        }
    }

    /** What an order button would send at this moment. */
    private Intent intent(Quick q) {
        if (q.quote == null) {
            return new Intent.Market(q.side, quantity(), hours());
        }
        return new Intent.AtQuote(q.side, q.quote, quote(q.atBid()), quantity(), hours());
    }

    /** The best bid or ask now, or 0. */
    private long quote(boolean bid) {
        Top top = market.top();
        return top == null ? 0 : bid ? top.bid() : top.ask();
    }

    private void trade(Quick q) {
        Decision d = orders.decide(intent(q));
        if (d.allowed()) {
            place(d, -1, System.nanoTime());
        } else {
            hint(d.blocked());
        }
    }

    private void reverse() {
        Decision d = orders.reverseWouldOpen();
        if (d.allowed()) {
            ask(new Question((live ? "LIVE: " : "") + "Close the position, then " + d.label() + "?" + (d.mustConfirm() ? "  Hard to borrow" : ""), null, orders::reverse),
                    d.mustConfirm());
        } else {
            hint("Cannot reverse: " + d.blocked());
        }
    }

    /** Asks first unless Auto Send is on. */
    private void ask(Question q, boolean always) {
        hint = "";
        if (autoSend.isSelected() && !always) {
            q.action.run();
        } else {
            question = q;
        }
        nextStrip = 0;
    }

    private void answer(boolean yes) {
        Question q = question;
        question = null;
        nextStrip = 0;
        dirty = true;
        if (q == null || !yes) {
            return;
        }
        if (q.decision == null) {
            q.action.run();
            return;
        }
        Decision now = orders.decide(q.decision.intent());
        if (now.allowed() && q.decision.request().equals(now.request())) {
            orders.submit(q.decision, System.nanoTime());
        } else {
            hint("Not sent: " + (now.allowed() ? "the market moved" : now.blocked()));
        }
    }

    // Drawing

    /** Runs once per screen refresh. */
    public void frame(long now) {
        // Read the versions first: a change that lands during this frame is then drawn in the next one.
        long marketVersion = market.version();
        long ordersVersion = orders.version();
        Top top = market.top();
        boolean fresh = marketVersion != drawnMarket;

        if (canvas.takeRedraw()) {
            grid.resize(canvas.visibleRows());
            dirty = true;
        }
        session(orders.session());
        long price = marketPrice(top);
        if (price > 0 && grid.follow(price, canvas.isHover() || press != null, now)) {
            zoomButtons();
            dirty = true;
        }
        if (flashRow >= 0 && System.nanoTime() > flashUntil) {
            flashRow = -1;
            dirty = true;
        }
        if (dirty || fresh || ordersVersion != drawnOrders) {
            depth.rebuild(market.books(), grid);
            AccountFeed.Snapshot account = orders.account();
            canvas.draw(grid, depth, top, orders.working(), account == null ? null : account.position(), session, hoverRow, flashRow,
                    ghost(), press instanceof DragPress d ? d.order.id() : null, message());
            if (ordersVersion != drawnOrders) {
                nextStrip = 0;
            }
            drawnMarket = marketVersion;
            drawnOrders = ordersVersion;
            dirty = false;
            if (fresh && top != null) {
                drawTimes.add(System.nanoTime() - top.arrival().nanos());
            }
        }
        if (now >= nextStrip) {
            nextStrip = now + 100_000_000L;
            badges();
            strip(top);
            messages();
        }
    }

    /**
     * The preview: what a click or drop here would do. While the button is down it shows what was pressed.
     * An order waiting for Send stays on the ladder while the mouse is elsewhere.
     */
    private LadderCanvas.Ghost ghost() {
        if (!orders.canTrade() || !grid.placed()) {
            return null;
        }
        if (hovered != null && !quick.get(hovered).isDisabled()) {
            return ghost(orders.decide(intent(hovered)), quoteRow(hovered.atBid()), quote(hovered.atBid()));
        }
        if (hoverRow >= 0) {
            long price = grid.priceAt(hoverRow);
            if (press instanceof DragPress d) {
                return ghost(orders.decide(new Intent.Move(d.order.id(), price)), hoverRow, price);
            }
            if (press instanceof CellPress c) {
                return ghost(c.shown, c.row, c.price);
            }
            Side side = canvas.sizeColumn(hoverX);
            if (side != null) {
                return ghost(orders.decide(click(side, price, control)), hoverRow, price);
            }
        }
        if (question != null && question.decision != null) {
            Decision d = question.decision;
            boolean buy = d.request().instruction().side() == Side.BUY;
            long price = d.request().price();
            if (price == 0) {
                return ghost(d, quoteRow(!buy), quote(!buy));
            }
            // A resting limit sits with its own side's sizes, and one that crosses with the other side's.
            long row = d.request().type() == OrderRequest.Type.STOP ? grid.rowOf(price)
                    : buy != d.crosses() ? grid.bidRow(price) : grid.askRow(price);
            return ghost(d, grid.indexOf(row), price);
        }
        return null;
    }

    private long quoteRow(boolean bid) {
        return grid.indexOf(bid ? grid.bidRow(quote(true)) : grid.askRow(quote(false)));
    }

    /** @param index the row on screen, which may be above or below what is visible */
    private LadderCanvas.Ghost ghost(Decision d, long index, long price) {
        if (d.request() == null || price <= 0) {
            return null;
        }
        // Off screen: point the way from the nearest edge, so it is not taken for that row's price.
        String away = index < 0 ? "▲ " : index >= grid.rows() ? "▼ " : "";
        Side side = d.request().instruction().side();
        long shares = !d.allowed() ? 0 : side == Side.BUY ? d.request().shares() : -d.request().shares();
        return new LadderCanvas.Ghost(side, (int) Math.clamp(index, 0, grid.rows() - 1), away + d.label(), !d.allowed(), shares, price);
    }

    private String message() {
        if (symbol == null) {
            return "Type a symbol, then press Return or Tab";
        }
        FeedEvent.State state = market.state();
        return switch (state.status()) {
            case CONNECTING -> "Connecting…";
            case FAILED -> state.detail();
            case RECONNECTING -> "Reconnecting: " + state.detail();
            case LIVE -> grid.placed() ? "" : "Waiting for the first price";
        };
    }

    private void session(Session now) {
        if (now == session) {
            return;
        }
        boolean first = session == null;
        boolean wasRegular = session == Session.REGULAR;
        session = now;
        dirty = true;
        nextStrip = 0;
        if (first || wasRegular != (now == Session.REGULAR)) {
            (now == Session.REGULAR ? regular : extended).setSelected(true);
            if (!first) {
                selectorFlashUntil = System.nanoTime() + 3 * FLASH;
            }
        }
    }

    private void badges() {
        boolean fills = session == Session.REGULAR;
        paint(sessionBadge, session.label(), fills ? "#12261e" : "#21262d", fills ? GAIN : session.fills(Hours.EXT) ? "#58a6ff" : WARNING);
        Shorting s = market.shorting();
        if (symbol == null || s == null || s.borrow() == Borrow.UNKNOWN) {
            paint(borrowBadge, symbol == null ? "" : "BORROW ?", "#21262d", MUTED);
        } else if (s.borrow() == Borrow.EASY) {
            paint(borrowBadge, "SHORTABLE", "#21262d", MUTED);
        } else if (s.borrow() == Borrow.HARD) {
            paint(borrowBadge, "HARD TO BORROW" + (s.rate() == null ? "" : " " + s.rate().toPlainString() + "%"), "#2d2410", "#d29922");
        } else {
            paint(borrowBadge, "NO SHORTING", "#2d1517", LOSS);
        }
        paint(restrictedBadge, s != null && Boolean.TRUE.equals(s.restricted()) ? "SSR" : "", "#2d1517", LOSS);
        String glow = System.nanoTime() < selectorFlashUntil ? "-fx-border-color: #d29922; -fx-border-width: 2;" : "";
        regular.setStyle(glow);
        extended.setStyle(glow);
        marketButtons();
    }

    /** Market orders need regular hours and REG. */
    private void marketButtons() {
        if (!quick.isEmpty()) {
            boolean off = session != Session.REGULAR || hours() != Hours.REG;
            quick.get(Quick.BUY_MARKET).setDisable(off);
            quick.get(Quick.SELL_MARKET).setDisable(off);
        }
    }

    private void messages() {
        if (System.nanoTime() > hintUntil || orders.notice() != seen) {
            hint = "";
        }
        boolean asking = question != null;
        for (Button b : List.of(send, dismiss)) {
            b.setVisible(asking);
            b.setManaged(asking);
        }
        boolean check = !asking && orders.needsCheck();
        checked.setVisible(check);
        checked.setManaged(check);
        String text;
        String color = PLAIN;
        if (asking) {
            text = question.text;
            color = "#ffffff";
        } else if (!hint.isEmpty()) {
            text = hint;
            color = WARNING;
        } else {
            OrderManager.Notice n = orders.notice();
            text = n.text();
            color = switch (n.tone()) {
                case INFO -> PLAIN;
                case GOOD -> GAIN;
                case BAD -> LOSS;
            };
        }
        message.setText(text);
        message.setStyle("-fx-text-fill: " + color + ";" + "-fx-font-size: 12;" + (asking ? "-fx-font-weight: bold;" : ""));
    }

    private void strip(Top top) {
        status.setVisible(symbol != null && grid.placed() && !grid.following());
        AccountFeed.Snapshot snapshot = orders.account();
        if (symbol == null || snapshot == null) {
            for (Label l : List.of(shares, average, open, day)) {
                show(l, "–", PLAIN);
            }
            note(symbol == null ? "" : "Position unknown: " + orders.accountUnknown(), MUTED);
            return;
        }
        AccountFeed.Position p = snapshot.position();
        int side = p.shares().signum();
        show(shares, side == 0 ? "Flat" : (side < 0 ? "SHORT " : "") + number(p.shares()), side < 0 ? SHORT : PLAIN);
        show(average, side == 0 ? "–" : Px.format(Px.of(p.averagePrice())), PLAIN);
        money(open, side == 0 || top == null || top.last() == 0 ? null : Profit.open(p, top.last()));
        money(day, p.dayGain());
        List<String> warnings = orders.warnings();
        long unpriced = snapshot.orders().stream().filter(o -> o.price() <= 0).count();
        if (!warnings.isEmpty()) {
            note(String.join("\n", warnings), WARNING);
        } else {
            note(unpriced == 0 ? "" : unpriced + " working without a price", MUTED);
        }
    }

    private void note(String text, String color) {
        note.setText(text);
        note.setStyle("-fx-text-fill: " + color + ";" + "-fx-font-size: 11;" + (color.equals(WARNING) ? "-fx-font-weight: bold;" : ""));
    }

    private static void money(Label label, BigDecimal value) {
        if (value == null) {
            show(label, "–", PLAIN);
            return;
        }
        BigDecimal cents = value.setScale(2, RoundingMode.HALF_UP);
        show(label, String.format(Locale.US, "%+,.2f", cents), cents.signum() > 0 ? GAIN : cents.signum() < 0 ? LOSS : PLAIN);
    }

    private static String number(BigDecimal n) {
        BigDecimal s = n.stripTrailingZeros();
        return String.format(Locale.US, "%,." + Math.max(0, s.scale()) + "f", s);
    }

    private static void show(Label label, String text, String color) {
        label.setText(text);
        label.setStyle("-fx-font-family: Menlo; -fx-font-size: 13; -fx-text-fill: " + color + ";");
    }

    /** Extra lines for the timing box. */
    public String timings() {
        String text = String.format(Locale.US, "%nladder drawn        p50 %5.1f  p99 %5.1f ms", drawTimes.percentile(50), drawTimes.percentile(99));
        return orders.clickToSent() < 0 ? text : text + String.format(Locale.US, "%nlast order  click to sent %.2f  answer %.0f ms",
                orders.clickToSent() / 1e6, orders.roundTrip() / 1e6);
    }
}
