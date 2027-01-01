package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.tape.TapeInbox;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeScroll;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** Time and Sales for the active symbol. {@link #frame} runs once per screen refresh. */
public final class TapePane extends BorderPane {

    /** How long the tape remembers a trade. */
    private static final Duration HISTORY = Duration.ofMinutes(4);
    static final long MOST_MINIMUM = 999_999_999;

    private final TradeFeed feed;
    private final TapeCanvas canvas = new TapeCanvas();
    private final TapeScroll scroll = new TapeScroll();
    private final SpeedBar speed = new SpeedBar();
    private final Label badge = Look.badge();
    private final Label status = new Label();
    private final Label count = new Label();
    private final Label debug = new Label();
    private final Button live = new Button("Jump to live");
    private final TextField minimum = new TextField();
    private final LatencyWindow drawTimes = new LatencyWindow(5_000);
    private final LatencyWindow frameGaps = new LatencyWindow(600);
    private final List<Long> arrivals = new ArrayList<>();

    private Supplier<String> moreTimings = () -> "";

    private String symbol;
    private TapeInbox inbox = new TapeInbox();
    private TapeModel model = new TapeModel();
    private BigDecimal minimumSize = BigDecimal.ZERO;
    private boolean dirty = true;
    private double wheel;
    private long lastFrame;
    private long nextStatus;
    private String message = "";

    public TapePane(SymbolContext context, TradeFeed feed) {
        this.feed = feed;

        Label title = new Label("Time & Sales");
        title.getStyleClass().add(Styles.TEXT_BOLD);
        status.getStyleClass().add(Styles.TEXT_MUTED);
        minimum.setPromptText("Any");
        minimum.setPrefColumnCount(5);
        minimum.getStyleClass().add(Styles.SMALL);
        minimum.textProperty().addListener((o, was, now) -> minimumSize(now));
        Label minimumLabel = new Label("Min size");
        minimumLabel.getStyleClass().add(Styles.TEXT_MUTED);
        HBox filter = new HBox(8, minimumLabel, minimum);
        filter.setAlignment(Pos.CENTER_LEFT);
        // When space runs short only the status text shrinks. The feed name must always be readable.
        for (Region r : List.of(title, count, minimumLabel, minimum)) {
            r.setMinWidth(Region.USE_PREF_SIZE);
        }
        status.setMinWidth(0);
        status.managedProperty().bind(status.textProperty().isNotEmpty());
        FlowBar bar = new FlowBar(10, new Insets(8, 14, 8, 14)).left(title, badge, status).right(count, filter);
        count.getStyleClass().add(Styles.TEXT_MUTED);
        setTop(new VBox(bar, speed));

        live.getStyleClass().addAll(Styles.ACCENT, Styles.SMALL);
        live.setOnAction(e -> {
            scroll.jumpToLive();
            dirty = true;
        });
        StackPane.setAlignment(live, Pos.TOP_CENTER);
        StackPane.setMargin(live, new Insets(34, 0, 0, 0));
        debug.setStyle("-fx-font-family: Menlo; -fx-font-size: 11; -fx-background-color: rgba(1,4,9,0.88);"
                + Look.textFill(Look.MUTED) + " -fx-padding: 8; -fx-background-radius: 6;");
        debug.setMouseTransparent(true);
        debug.setVisible(false);
        StackPane.setAlignment(debug, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(debug, new Insets(0, 14, 14, 0));
        setCenter(new StackPane(canvas, live, debug));

        canvas.setFocusTraversable(true);
        canvas.setOnMousePressed(e -> canvas.requestFocus());
        canvas.setOnScroll(e -> {
            // Trackpads send many small steps, so add them up into whole rows.
            wheel -= e.getDeltaY() / RowCanvas.ROW;
            int rows = (int) wheel;
            wheel -= rows;
            scrollBy(rows);
        });
        canvas.setOnKeyPressed(e -> {
            int page = canvas.visibleRows() - 1;
            if (e.getCode() == KeyCode.HOME) {
                scroll.jumpToLive();
                dirty = true;
            } else {
                scrollBy(switch (e.getCode()) {
                    case UP -> -1;
                    case DOWN -> 1;
                    case PAGE_UP -> -page;
                    case PAGE_DOWN -> page;
                    default -> 0;
                });
            }
        });

        context.onChange(this::load);
    }

    /** Adds another view's timings to the timing box. */
    public void alsoShow(Supplier<String> timings) {
        moreTimings = timings;
    }

    /** Shows or hides the timing box. It is for test and simulated data only, never the real market. */
    public void toggleDebug() {
        if (feed.info().isReal()) {
            return;
        }
        debug.setVisible(!debug.isVisible());
        nextStatus = 0;
    }

    /** @param newSymbol null to show nothing */
    private void load(String newSymbol) {
        symbol = newSymbol;
        // A fresh inbox: anything still arriving for the old symbol goes to the old one and is ignored.
        TapeInbox old = inbox;
        inbox = new TapeInbox();
        model = new TapeModel();
        model.setMinimumSize(minimumSize);
        scroll.jumpToLive();
        dirty = true;
        nextStatus = 0;
        if (newSymbol != null) {
            feed.subscribe(newSymbol, inbox);
        }
        feed.unsubscribe(old);
    }

    void close() {
        feed.unsubscribe(inbox);
    }

    long minimumSize() {
        return minimumSize.longValue();
    }

    List<Double> columns() {
        return canvas.columns().shares();
    }

    /** Puts back what the user had set. */
    void restore(long smallest, List<Double> columns) {
        minimum.setText(smallest == 0 ? "" : String.valueOf(smallest));
        canvas.columns().use(columns);
        canvas.redraw();
    }

    private void minimumSize(String text) {
        String digits = text.replace(",", "").strip();
        boolean valid = digits.matches("\\d{0,9}");
        minimum.pseudoClassStateChanged(Styles.STATE_DANGER, !valid);
        if (valid) {
            minimumSize = digits.isEmpty() ? BigDecimal.ZERO : new BigDecimal(digits);
            model.setMinimumSize(minimumSize);
            scroll.jumpToLive();
            dirty = true;
        }
    }

    private void scrollBy(int rows) {
        if (rows != 0) {
            scroll.scrollBy(rows, model.size(), canvas.visibleRows());
            dirty = true;
        }
    }

    /** Takes in everything that arrived since the last frame and draws once. */
    public void frame(long now) {
        if (lastFrame != 0) {
            frameGaps.add(now - lastFrame);
        }
        lastFrame = now;

        arrivals.clear();
        int events = inbox.drain(e -> {
            model.apply(e);
            if (e instanceof FeedEvent.Trade t) {
                arrivals.add(t.arrival().nanos());
            }
        });
        int forgotten = model.forgetBefore(Instant.now().minus(HISTORY));
        if (forgotten > 0) {
            scroll.oldestRemoved(forgotten);
            dirty = true;
        }
        boolean refresh = now >= nextStatus;
        if (refresh) {
            nextStatus = now + 250_000_000L;
            updateStatus();
        }
        dirty |= canvas.takeRedraw() | events > 0;
        if (dirty && canvas.isShown()) {
            canvas.draw(model, scroll, message);
            dirty = false;
            long drawn = System.nanoTime();
            for (long arrived : arrivals) {
                drawTimes.add(drawn - arrived);
            }
        }
        if (live.isVisible() == scroll.live()) {
            live.setVisible(!scroll.live());
        }
    }

    private void updateStatus() {
        FeedInfo info = feed.info();
        boolean open = info.isOpen(Instant.now());
        FeedEvent.State state = model.state();
        boolean isLive = symbol != null && state.status() == FeedEvent.Status.LIVE;

        boolean silent = isLive && feed.isSilent();

        boolean good = open && isLive && !silent && info.isReal();
        Look.paint(badge, open ? info.label() : info.closed(), good ? Look.GOOD_SHADE : Look.AMBER_SHADE, good ? Look.GOOD : Look.AMBER);
        status.setText(symbol == null ? "" : switch (state.status()) {
            case CONNECTING -> "Connecting…";
            case LIVE -> silent ? "No answer, trades may be missing" : scroll.live() ? "" : "Paused, still collecting";
            case RECONNECTING -> "Reconnecting: " + state.detail();
            case FAILED -> "Not connected";
        });
        count.setText(symbol == null ? "" : String.format(Locale.US, "%,d trades in %d min", model.kept(), HISTORY.toMinutes()));

        Instant now = Instant.now();
        speed.show(isLive ? model.since(now.minusSeconds(SpeedBar.SPEED)) : null, isLive ? model.since(now.minusSeconds(SpeedBar.SHARES)) : null);

        String next = symbol == null ? Look.NO_SYMBOL
                : state.status() == FeedEvent.Status.FAILED ? state.detail()
                : !open ? info.closed() + ". This feed runs " + info.opens() + " to " + info.closes() + " ET on trading days"
                : !isLive ? "Connecting…"
                : model.trades() == 0 ? "Waiting for the first trade"
                : model.kept() == 0 ? "No trades in the last " + HISTORY.toMinutes() + " minutes"
                : "No trades this large in the last " + HISTORY.toMinutes() + " minutes";
        if (!next.equals(message)) {
            message = next;
            dirty = true;
        }
        if (debug.isVisible()) {
            debug.setText(debugText() + moreTimings.get());
        }
    }

    /** "Drawn" means our drawing code finished. The screen shows it at its next refresh. */
    String debugText() {
        long received = inbox.tradesReceived();
        return String.format(Locale.US, "received to drawn  p50 %5.1f  p99 %5.1f ms%nframe gap          p50 %5.1f  max %5.1f ms%n"
                        + "trades received %,d  handled %,d%nin memory %,d%nunmatched corrections %,d",
                drawTimes.percentile(50), drawTimes.percentile(99), frameGaps.percentile(50), frameGaps.percentile(100),
                received, model.trades(), model.kept(), model.unmatched());
    }
}
