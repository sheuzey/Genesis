package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.blotter.Blotter;
import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.blotter.DayResult;
import com.heuzey.genesis.blotter.Group;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.orders.OrderManager.Notice;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/** The orders and trades of the day in one account, and under them what each stock made. It can cancel orders, and never sends any. */
final class BlotterWindow {

    private static final long REFRESH_EVERY = 250_000_000L;
    private static final int SETTLING = 30;
    private static final long NEWS_STAYS = 10_000_000_000L;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);

    private final Stage stage = new Stage();
    private final LadderWindows.Services services;
    private final List<ToggleButton> choices = new ArrayList<>();
    private final Label account = Look.badge();
    private final Label date = new Label();
    private final Label message = new Label();
    private final Tooltip whole = new Tooltip();
    private final Label missing = new Label();
    /** Only there while the real account shows. Simulated trades must not get among the real ones in Chronicles. */
    private final Button export = new Button("Export…");
    /** Null until it is opened. */
    private ExportWindow exporter;
    private final TableCanvas orders;
    private final TableCanvas results;
    private final boolean byBroker;
    private final SplitPane tables;
    private final Set<Group> closed;
    private SavedBlotter place;
    private int settling;
    /** Null while the window is closed. */
    private Blotter blotter;
    private Book book;
    /** Whether a ladder sends real orders. */
    private boolean live;
    private long nextRefresh;
    /** Whose orders the table has now, or null if it must be filled again. */
    private AccountDay listed;
    /** The latest about a cancel, and when it came. */
    private Notice news;
    private long newsAt;

    /**
     * @param place   where it was last time
     * @param windows hears that it closed
     */
    BlotterWindow(SavedBlotter place, LadderWindows windows, LadderWindows.Services services) {
        this.place = place;
        this.services = services;
        closed = EnumSet.noneOf(Group.class);
        closed.addAll(place.closed());
        orders = new TableCanvas(BlotterTables.ORDERS, group -> {
            if (!closed.remove((Group) group)) {
                closed.add((Group) group);
            }
            listed = null;
            refresh();
        }, id -> blotter.cancel(id));
        byBroker = services.books().stream().anyMatch(Book::real);
        results = new TableCanvas(byBroker ? Stream.concat(BlotterTables.RESULTS.stream(), Stream.of(BlotterTables.BY_BROKER)).toList()
                : BlotterTables.RESULTS, heading -> {
        }, id -> {
        });
        orders.columns().use(place.orders());
        results.columns().use(place.results());

        message.setTooltip(whole);
        missing.setStyle(Look.textFill(Look.AMBER));
        date.getStyleClass().add(Styles.TEXT_MUTED);
        date.setMinWidth(Region.USE_PREF_SIZE);
        Look.small(export);
        export.setTooltip(new Tooltip("Save the trades of one or more days to a file for Chronicles"));
        export.managedProperty().bind(export.visibleProperty());
        export.setOnAction(e -> {
            if (exporter == null) {
                exporter = new ExportWindow(book.account());
            }
            exporter.open(stage);
        });
        tables = new SplitPane(part(new HBox(12, title("Orders and trades"), chooser(), account, message, gap(), date, export), orders),
                part(new HBox(12, title("P/L today"), muted("Before fees"), missing), results));
        tables.setOrientation(Orientation.VERTICAL);
        // The theme gives its background to the root, but not to a split pane.
        Scene scene = new Scene(new BorderPane(tables));
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), this::close);
        stage.setTitle("Genesis: Blotter");
        stage.setScene(scene);
        stage.setMinWidth(SavedBlotter.MIN_WIDTH);
        stage.setMinHeight(SavedBlotter.MIN_HEIGHT);
        // Once it is hidden, its last place is no longer known.
        stage.setOnCloseRequest(e -> state());
        stage.setOnHidden(e -> {
            choose(null);
            if (exporter != null) {
                exporter.close();
            }
            windows.blotterClosed();
        });
    }

    private static Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add(Styles.TEXT_BOLD);
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private static Label muted(String text) {
        Label l = new Label(text);
        l.getStyleClass().add(Styles.TEXT_MUTED);
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private static Region gap() {
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        return gap;
    }

    private static BorderPane part(HBox head, TableCanvas table) {
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(8, 14, 8, 14));
        BorderPane part = new BorderPane(table);
        part.setTop(head);
        part.setMinHeight(130);
        return part;
    }

    /** Buttons for the accounts, or nothing if there is only one. */
    private HBox chooser() {
        ToggleGroup group = new ToggleGroup();
        for (Book b : services.books()) {
            ToggleButton choice = new ToggleButton(b.name());
            Look.small(choice);
            choice.setToggleGroup(group);
            choice.setOnAction(e -> choose(b));
            choices.add(choice);
        }
        HBox box = new HBox(4);
        if (choices.size() > 1) {
            box.getChildren().addAll(choices);
        }
        box.setMinWidth(Region.USE_PREF_SIZE);
        return box;
    }

    /** Null for none. */
    private void choose(Book next) {
        if (next != book) {
            if (blotter != null) {
                blotter.close();
            }
            blotter = next == null ? null : new Blotter(next, services.depth(), services.history());
            export.setVisible(next != null && next.real());
            book = next;
            listed = null;
            news = null;
            // A click that was meant for the other account must not find anything here.
            orders.show(List.of(), null, "");
        }
        for (int i = 0; i < choices.size(); i++) {
            choices.get(i).setSelected(services.books().get(i) == book);
        }
        if (book != null) {
            // With a choice, the button already says that it is simulated.
            Look.paint(account, book.real() ? "REAL ACCOUNT" : choices.size() > 1 ? "" : "SIMULATED", book.real() ? Look.LIVE : Look.AMBER_SHADE,
                    book.real() ? Look.BRIGHT : Look.AMBER);
            refresh();
        }
    }

    /**
     * The real account if there is one, also while every ladder is simulated: the broker has its whole day, and the
     * simulated one is empty after every launch.
     */
    private Book usual() {
        return services.books().stream().filter(Book::real).findFirst().orElse(services.books().getFirst());
    }

    /** Opens it, or brings it to the front. */
    void open() {
        if (!stage.isShowing()) {
            place = place.onScreen(LadderWindows.screens());
            stage.setX(place.x());
            stage.setY(place.y());
            stage.setWidth(place.width());
            stage.setHeight(place.height());
            settling = SETTLING;
            choose(usual());
            stage.show();
        }
        stage.setIconified(false);
        stage.toFront();
    }

    void close() {
        state();
        stage.close();
    }

    /** @param anyLive whether a ladder sends real orders. When one starts to, the real account shows */
    void frame(long now, boolean anyLive) {
        if (!stage.isShowing()) {
            return;
        }
        if (settling > 0) {
            settling--;
            tables.setDividerPositions(place.divider());
        }
        if (anyLive && !live) {
            choose(usual());
        }
        live = anyLive;
        if (now >= nextRefresh) {
            nextRefresh = now + REFRESH_EVERY;
            refresh();
        }
        orders.frame();
        results.frame();
    }

    private void refresh() {
        AccountDay day = blotter.day();
        String unknown = blotter.unknown();
        tell(day == null || unknown == null ? "" : "Not up to date: " + unknown);
        date.setText(day == null ? "" : DATE.format(day.date()));
        if (day == null) {
            orders.show(List.of(), null, unknown);
            results.show(List.of(), null, "");
            missing.setText("");
            listed = null;
            return;
        }
        List<DayResult> made = blotter.results();
        if (day != listed) {
            listed = day;
            orders.show(BlotterTables.orders(day, closed, blotter.canCancel()), null, "");
        }
        results.show(BlotterTables.results(made, byBroker), BlotterTables.total(made, byBroker),
                book.real() ? "No trades today" : "No simulated trades since Genesis started");
        missing.setText(BlotterTables.missing(made));
    }

    /** Says how a cancel went for a while, and otherwise if something is wrong. */
    private void tell(String trouble) {
        Notice latest = blotter.notice();
        if (latest != news) {
            news = latest;
            newsAt = System.nanoTime();
        }
        boolean isNews = !news.text().isEmpty() && System.nanoTime() - newsAt < NEWS_STAYS;
        message.setText(isNews ? news.text() : trouble);
        message.setStyle(Look.textFill(isNews ? Look.color(news.tone()) : Look.AMBER));
        whole.setText(message.getText());
    }

    /** Where it is, or was before it was closed, minimized or full screen. */
    SavedBlotter state() {
        if (!stage.isShowing()) {
            return place.with(false);
        }
        double divider = settling > 0 ? place.divider() : tables.getDividerPositions()[0];
        boolean free = !stage.isIconified() && !stage.isFullScreen();
        place = new SavedBlotter(free ? stage.getX() : place.x(), free ? stage.getY() : place.y(), free ? stage.getWidth() : place.width(),
                free ? stage.getHeight() : place.height(), divider, orders.columns().shares(), results.columns().shares(), Set.copyOf(closed), true);
        return place;
    }
}
