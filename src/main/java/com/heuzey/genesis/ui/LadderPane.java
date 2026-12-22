package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.ladder.AccountState;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.ladder.MarketState;
import com.heuzey.genesis.ladder.Profit;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

/** The price ladder for the active symbol. View only: nothing here can send an order. */
public final class LadderPane extends BorderPane {

    private static final String GAIN = "#3fb950";
    private static final String LOSS = "#f85149";
    private static final String SHORT = "#d2a8ff";
    private static final String PLAIN = "#c9d1d9";

    private final DepthFeed feed;
    private final AccountFeed account;
    private final LadderCanvas canvas = new LadderCanvas();
    private final LadderGrid grid = new LadderGrid();
    private final Depth depth = new Depth();
    private final Label status = new Label();
    private final Label step = new Label();
    private final Button zoomIn = new Button("+");
    private final Button zoomOut = new Button("−");
    private final Button center = new Button("Center");
    private final Label shares = new Label();
    private final Label average = new Label();
    private final Label open = new Label();
    private final Label day = new Label();
    private final Label note = new Label();
    private final LatencyWindow drawTimes = new LatencyWindow(1_000);

    private String symbol;
    private MarketState market = new MarketState();
    private AccountState holdings = new AccountState();
    private long drawnVersion = -1;
    private AccountFeed.Snapshot drawnSnapshot;
    private long nextStrip;
    private int hover = -1;
    private double wheel;
    private boolean dirty = true;

    public LadderPane(SymbolContext context, DepthFeed feed, AccountFeed account, boolean simulated) {
        this.feed = feed;
        this.account = account;

        Label title = new Label("Ladder");
        title.getStyleClass().add(Styles.TEXT_BOLD);
        HBox badges = new HBox(6, badge("VIEW ONLY", "#21262d", "#8b949e"));
        if (simulated) {
            badges.getChildren().add(badge("SIMULATED", "#2d2410", "#d29922"));
        }
        badges.setAlignment(Pos.CENTER_LEFT);
        status.getStyleClass().add(Styles.TEXT_MUTED);
        status.setMinWidth(0);
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        step.getStyleClass().add(Styles.TEXT_MUTED);
        for (Button b : List.of(zoomIn, zoomOut, center)) {
            b.getStyleClass().add(Styles.SMALL);
            b.setFocusTraversable(false);
            b.setMinWidth(Region.USE_PREF_SIZE);
        }
        zoomIn.setTooltip(new Tooltip("Zoom in: smaller price steps"));
        zoomOut.setTooltip(new Tooltip("Zoom out: larger price steps"));
        zoomIn.setOnAction(e -> zoom(-1));
        zoomOut.setOnAction(e -> zoom(1));
        center.setOnAction(e -> center());
        HBox bar = new HBox(8, title, badges, status, space, step, zoomOut, zoomIn, center);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 14, 8, 14));

        note.getStyleClass().add(Styles.TEXT_MUTED);
        note.setMinWidth(0);
        note.setWrapText(true);
        HBox.setHgrow(note, Priority.ALWAYS);
        HBox strip = new HBox(24, cell("POSITION", shares), cell("AVG PRICE", average), cell("OPEN P/L", open),
                cell("DAY P/L", day), note);
        strip.setAlignment(Pos.CENTER_LEFT);
        strip.setPadding(new Insets(8, 14, 8, 14));
        strip.setMinHeight(58);
        strip.setStyle("-fx-border-color: #21262d transparent transparent transparent;");

        setTop(bar);
        setCenter(canvas);
        setBottom(strip);
        zoomButtons();

        canvas.setOnScroll(e -> {
            wheel -= e.getDeltaY() / LadderCanvas.ROW;
            int rows = (int) wheel;
            wheel -= rows;
            if (rows != 0 && grid.placed()) {
                grid.scroll(rows);
                dirty = true;
            }
        });
        canvas.setOnMouseMoved(e -> hover(canvas.rowAt(e.getY())));
        canvas.setOnMouseExited(e -> hover(-1));

        context.onChange(this::load);
    }

    private static Label badge(String text, String background, String color) {
        Label badge = new Label(text);
        badge.setPadding(new Insets(2, 8, 2, 8));
        badge.setMinWidth(Region.USE_PREF_SIZE);
        badge.setStyle("-fx-background-radius: 10; -fx-font-size: 11; -fx-font-weight: bold;"
                + "-fx-background-color: " + background + "; -fx-text-fill: " + color + ";");
        return badge;
    }

    private static VBox cell(String name, Label value) {
        Label label = new Label(name);
        label.setStyle("-fx-font-size: 10; -fx-font-weight: bold; -fx-text-fill: #8b949e;");
        value.setStyle("-fx-font-family: Menlo; -fx-font-size: 13;");
        VBox box = new VBox(2, label, value);
        box.setMinWidth(76);
        return box;
    }

    private void load(String newSymbol) {
        if (symbol != null && !symbol.equals(newSymbol)) {
            feed.unsubscribe(symbol);
        }
        symbol = newSymbol;
        // Fresh mailboxes: anything still arriving for the old symbol lands in the old ones and is ignored.
        market = new MarketState();
        holdings = new AccountState();
        grid.reset();
        drawnVersion = -1;
        drawnSnapshot = null;
        nextStrip = 0;
        dirty = true;
        feed.subscribe(newSymbol, market);
        account.follow(newSymbol, holdings);
    }

    private void hover(int row) {
        if (row != hover) {
            hover = row;
            dirty = true;
        }
    }

    private void zoom(int by) {
        grid.zoom(by);
        zoomButtons();
        dirty = true;
    }

    private void zoomButtons() {
        zoomIn.setDisable(!grid.canZoom(-1));
        zoomOut.setDisable(!grid.canZoom(1));
        step.setText("$" + Px.format(grid.increment()));
    }

    private void center() {
        long price = marketPrice(market.top());
        if (price > 0) {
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

    /** Runs once per screen refresh. */
    public void frame(long now) {
        // Read the version first: a change that lands during this frame is then drawn in the next one.
        long version = market.version();
        Top top = market.top();
        AccountFeed.Snapshot snapshot = holdings.snapshot();
        boolean fresh = version != drawnVersion;

        if (canvas.takeRedraw()) {
            grid.resize(canvas.visibleRows());
            dirty = true;
        }
        long price = marketPrice(top);
        if (price > 0 && grid.follow(price, canvas.isHover())) {
            zoomButtons();
            dirty = true;
        }
        if (dirty || fresh || snapshot != drawnSnapshot) {
            depth.rebuild(market.books(), grid);
            canvas.draw(grid, depth, top, snapshot == null ? List.of() : snapshot.orders(), hover, message());
            drawnVersion = version;
            drawnSnapshot = snapshot;
            dirty = false;
            if (fresh && top != null) {
                drawTimes.add(System.nanoTime() - top.arrival().nanos());
            }
        }
        if (now >= nextStrip) {
            nextStrip = now + 100_000_000L;
            strip(top, snapshot);
        }
    }

    private String message() {
        if (symbol == null) {
            return "Type a symbol and press Return";
        }
        FeedEvent.State state = market.state();
        return switch (state.status()) {
            case CONNECTING -> "Connecting…";
            case FAILED -> state.detail();
            case RECONNECTING -> "Reconnecting: " + state.detail();
            case LIVE -> grid.placed() ? "" : "Waiting for the first price";
        };
    }

    private void strip(Top top, AccountFeed.Snapshot snapshot) {
        status.setText(symbol != null && grid.placed() && !grid.following() ? "Scrolled away from the market" : "");
        if (symbol == null || snapshot == null) {
            for (Label l : List.of(shares, average, open, day)) {
                show(l, "–", PLAIN);
            }
            note.setText(symbol == null ? "" : "Position unknown: " + holdings.unknown());
            return;
        }
        AccountFeed.Position p = snapshot.position();
        int side = p.shares().signum();
        show(shares, side == 0 ? "Flat" : (side < 0 ? "SHORT " : "") + number(p.shares()), side < 0 ? SHORT : PLAIN);
        show(average, side == 0 ? "–" : Px.format(Px.of(p.averagePrice())), PLAIN);
        money(open, side == 0 || top == null || top.last() == 0 ? null : Profit.open(p, top.last()));
        money(day, p.dayGain());
        long unpriced = snapshot.orders().stream().filter(o -> o.price() <= 0).count();
        note.setText(unpriced == 0 ? "" : unpriced + " working without a price");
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

    /** One line for the timing box. */
    public String timings() {
        return String.format(Locale.US, "%nladder drawn        p50 %5.1f  p99 %5.1f ms", drawTimes.percentile(50), drawTimes.percentile(99));
    }
}
