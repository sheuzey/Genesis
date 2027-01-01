package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.scanner.HaltList;
import com.heuzey.genesis.scanner.Halted;
import com.heuzey.genesis.scanner.ScanFilter;
import com.heuzey.genesis.scanner.Scanner;
import com.heuzey.genesis.scanner.Scanner.Result;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;

/** The stocks that run right now, those that moved the most today, and those that are halted. A click loads one in the ladder that was used last. */
final class ScannerWindow {

    private static final long REFRESH_EVERY = 250_000_000L;
    private static final int SETTLING = 30;
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(FeedInfo.MARKET);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);

    private final Stage stage = new Stage();
    /** Null on a feed without all stocks. */
    private final Scanner scanner;
    private final HaltList halted;
    private final Label status = new Label();
    private final Label runStatus = new Label();
    private final Label runTrouble = trouble();
    private final Label trouble = trouble();
    private final Label haltTrouble = trouble();
    private final NumberBox lowest = new NumberBox("Price $", "", "The lowest price", this::changed);
    private final NumberBox highest = new NumberBox("to", "", "The highest price", this::changed);
    private final NumberBox rise = new NumberBox("Up at least", "%", "From the lowest price within the minutes beside it. Leave it empty to look for none", this::changed);
    private final NumberBox minutes = new NumberBox("within", "min", "1 to " + ScanFilter.MOST_MINUTES + " minutes", this::changed);
    private final ToggleButton sound = new ToggleButton();
    private final NumberBox change = new NumberBox("Up at least", "%", "Since the closing price of the day before", this::changed);
    private final NumberBox relative = new NumberBox("Volume at least", "x", "Today's shares so far, compared with a whole usual day: the average of the last 20", this::changed);
    private final NumberBox shares = new NumberBox("Float up to", "M", "In millions of shares. Stocks whose float is not known stay in the list", this::changed);
    private final ToggleButton withNews = new ToggleButton("With news");
    private final ToggleButton alarm = new ToggleButton();
    private final TableCanvas runners;
    private final TableCanvas movers;
    private final TableCanvas halts;
    private final SplitPane tables;
    /** The sound is asked for on the thread of the trades. */
    private volatile boolean sounds;
    private ScanFilter filter;
    private SavedScanner place;
    private int settling;
    private long nextRefresh;

    /**
     * @param place   where it was last time
     * @param windows loads what was clicked, and hears that this closed
     */
    ScannerWindow(SavedScanner place, LadderWindows windows, LadderWindows.Tools tools) {
        this.place = place;
        scanner = tools.scanner();
        halted = tools.halts();
        runners = new TableCanvas(ScannerTables.RUNNERS, heading -> {
        }, id -> {
        }).onOpen(windows::loadInLast);
        movers = new TableCanvas(ScannerTables.MOVERS, heading -> {
        }, id -> {
        }).onOpen(windows::loadInLast);
        halts = new TableCanvas(ScannerTables.HALTS, heading -> {
        }, id -> {
        }).onOpen(windows::loadInLast);
        runners.columns().use(place.runners());
        movers.columns().use(place.movers());
        halts.columns().use(place.halts());
        show(place.filter());

        for (Label l : List.of(status, runStatus)) {
            l.getStyleClass().add(Styles.TEXT_MUTED);
            l.setMinWidth(Region.USE_PREF_SIZE);
        }
        Button usual = new Button("Usual");
        Look.small(withNews, sound, alarm, usual);
        withNews.setTooltip(new Tooltip("Only stocks with an article since the last close"));
        withNews.setOnAction(e -> changed());
        usual.setTooltip(new Tooltip("Common numbers to begin with. Nothing shows that they work better than others"));
        usual.setOnAction(e -> {
            show(ScanFilter.USUAL);
            changed();
        });
        alarm.setTooltip(new Tooltip("A sound when the stock of a ladder gets within 1% of the price at which it halts, also while this window is closed"));
        alarm.selectedProperty().addListener((o, before, on) -> alarm.setText(on ? "Halt alarm: on" : "Halt alarm: off"));
        alarm.setText("Halt alarm: off");
        alarm.setSelected(place.alarm());

        sound.setTooltip(new Tooltip("A sound when a stock starts to run that did not do so in the last 10 minutes, for as long as this window is open"));
        sound.selectedProperty().addListener((o, before, on) -> {
            sound.setText(on ? "Sound: on" : "Sound: off");
            sounds = on;
        });
        sound.setText("Sound: off");
        sound.setSelected(place.sound());
        if (scanner != null) {
            scanner.onRun(() -> {
                if (sounds) {
                    tools.ping().run();
                }
            });
        }

        HBox both = new HBox(14, new HBox(6, lowest, highest), shares, usual);
        both.setAlignment(Pos.CENTER_LEFT);
        both.setPadding(new Insets(9, 14, 9, 14));
        VBox forRuns = new VBox(head(title("Running now"), runTrouble, runStatus), new FlowBar(14, new Insets(0, 14, 9, 14)).left(new HBox(6, rise, minutes), sound));
        VBox forMovers = new VBox(head(title("Movers of the day"), trouble, status), new FlowBar(14, new Insets(0, 14, 9, 14)).left(change, relative, withNews));
        tables = new SplitPane(part(forRuns, runners), part(forMovers, movers), part(head(title("Halts"), haltTrouble, alarm), halts));
        tables.setOrientation(Orientation.VERTICAL);
        // In the order that the Tab key goes through them.
        BorderPane all = new BorderPane();
        all.setTop(both);
        all.setCenter(tables);
        Scene scene = new Scene(all);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), this::close);
        stage.setTitle("Genesis: Scanner");
        stage.setScene(scene);
        stage.setMinWidth(SavedScanner.MIN_WIDTH);
        stage.setMinHeight(SavedScanner.MIN_HEIGHT);
        // Once it is hidden, its last place is no longer known.
        stage.setOnCloseRequest(e -> state());
        stage.setOnHidden(e -> {
            if (scanner != null) {
                scanner.close();
            }
            halted.close();
            windows.toolClosed();
        });
    }

    private static Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add(Styles.TEXT_BOLD);
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    /** What is wrong, with the whole text in a tooltip, because it can be long. */
    private static Label trouble() {
        Label l = new Label();
        l.setStyle(Look.textFill(Look.AMBER));
        l.setMinWidth(0);
        l.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(l, Priority.ALWAYS);
        Tooltip whole = new Tooltip();
        whole.textProperty().bind(l.textProperty());
        l.setTooltip(whole);
        return l;
    }

    private static HBox head(Node... nodes) {
        HBox head = new HBox(12, nodes);
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(8, 14, 8, 14));
        return head;
    }

    private static BorderPane part(Region head, TableCanvas table) {
        BorderPane part = new BorderPane(table);
        part.setTop(head);
        part.setMinHeight(120);
        return part;
    }

    // The filter

    private void show(ScanFilter f) {
        filter = f;
        lowest.value(BigDecimal.valueOf(f.lowest(), 4));
        highest.value(BigDecimal.valueOf(f.highest(), 4));
        change.value(BigDecimal.valueOf(f.change()));
        relative.value(BigDecimal.valueOf(f.relative()));
        shares.value(BigDecimal.valueOf(f.shares()).divide(MILLION));
        withNews.setSelected(f.withNews());
        rise.value(BigDecimal.valueOf(f.rise()));
        minutes.value(BigDecimal.valueOf(f.minutes()));
    }

    private void changed() {
        filter = new ScanFilter(Px.of(lowest.value()), Px.of(highest.value()), change.value().doubleValue(), relative.value().doubleValue(),
                shares.value().multiply(MILLION).longValue(), withNews.isSelected(), rise.value().doubleValue(),
                Math.clamp(minutes.value().intValue(), 1, ScanFilter.MOST_MINUTES));
        if (scanner != null && stage.isShowing()) {
            scanner.filter(filter);
        }
    }

    // The window

    /** Opens it, or brings it to the front. */
    void open() {
        if (!stage.isShowing()) {
            place = place.onScreen(LadderWindows.screens());
            stage.setX(place.x());
            stage.setY(place.y());
            stage.setWidth(place.width());
            stage.setHeight(place.height());
            settling = SETTLING;
            if (scanner != null) {
                scanner.filter(filter);
                scanner.open();
            }
            halted.open();
            stage.show();
            // No box has the keyboard, so that none is changed by accident.
            tables.requestFocus();
        }
        stage.setIconified(false);
        stage.toFront();
    }

    void close() {
        state();
        stage.close();
    }

    boolean hasAlarm() {
        return alarm.isSelected();
    }

    void frame(long now) {
        if (!stage.isShowing()) {
            return;
        }
        if (settling > 0) {
            settling--;
            tables.setDividerPositions(place.dividers().stream().mapToDouble(d -> d).toArray());
        }
        if (now >= nextRefresh) {
            nextRefresh = now + REFRESH_EVERY;
            refresh();
        }
        runners.frame();
        movers.frame();
        halts.frame();
    }

    private void refresh() {
        Instant now = Instant.now();
        List<Halted> all = halted.now();
        halts.show(ScannerTables.halts(all, now), null, "No stock is halted");
        haltTrouble.setText(halted.problem());
        if (scanner == null) {
            runners.show(List.of(), null, "This needs Alpaca's plan with all exchanges");
            movers.show(List.of(), null, "The scanner needs Alpaca's plan with all exchanges");
            return;
        }
        Result r = scanner.result();
        Set<String> on = all.stream().filter(h -> h.halt().isOn()).map(Halted::symbol).collect(Collectors.toSet());
        int heard = scanner.listensTo();
        runners.show(ScannerTables.runners(scanner.runners(), on, now), null, filter.rise() <= 0 ? "Enter how much a stock has to rise" : heard > 0 ? "No stock started to run" : "Waiting for the live trades");
        runStatus.setText(heard > 0 ? "Listening to every trade of %,d stocks".formatted(heard) : "");
        runTrouble.setText(filter.rise() <= 0 || scanner.silence().isEmpty() ? "" : "No live trades: " + scanner.silence());
        movers.show(ScannerTables.movers(r.movers(), on, now), null, r.at() != null ? "No stock fits these numbers now" : r.problem().isEmpty() ? "Looking through all stocks" : r.problem());
        trouble.setText(r.at() == null ? "" : r.problem().isEmpty() ? r.missing() : "Not up to date: " + r.problem());
        status.setText(r.at() == null ? "" : day(r.day(), now) + "%,d of %,d stocks at %s ET".formatted(r.movers().size(), r.stocks(), TIME.format(r.at())));
    }

    /** Empty for today. */
    private static String day(LocalDate day, Instant now) {
        return day.equals(LocalDate.ofInstant(now, FeedInfo.MARKET)) ? "" : DAY.format(day) + ": ";
    }

    /** Where it is, or was before it was closed, minimized or full screen. */
    SavedScanner state() {
        if (!stage.isShowing()) {
            place = new SavedScanner(place.x(), place.y(), place.width(), place.height(), place.dividers(), place.runners(), place.movers(), place.halts(), filter,
                    sound.isSelected(), alarm.isSelected(), false);
            return place;
        }
        List<Double> dividers = settling > 0 ? place.dividers() : DoubleStream.of(tables.getDividerPositions()).boxed().toList();
        boolean free = !stage.isIconified() && !stage.isFullScreen();
        place = new SavedScanner(free ? stage.getX() : place.x(), free ? stage.getY() : place.y(), free ? stage.getWidth() : place.width(),
                free ? stage.getHeight() : place.height(), dividers, runners.columns().shares(), movers.columns().shares(), halts.columns().shares(), filter,
                sound.isSelected(), alarm.isSelected(), true);
        return place;
    }
}
