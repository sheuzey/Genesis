package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.blotter.TradeFile;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.BookedTrades;
import com.heuzey.genesis.feed.FeedInfo;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;

/** Saves the real trades of some days to a file for Chronicles. It only reads from the broker. */
final class ExportWindow {

    /** About a year. */
    private static final int MOST_DAYS = 250;
    private static final double WIDTH = 480;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);
    private static final DateTimeFormatter DAY_AND_YEAR = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US);

    private final AccountFeed account;
    private final Supplier<LocalDate> today;
    private final Function<String, Path> choose;
    private final Stage stage = new Stage();
    final Spinner<Integer> days = new Spinner<>();
    final Label range = Look.text("", Look.TEXT);
    final Button save = new Button("Save as…");
    final Label result = Look.text("", Look.MUTED);

    ExportWindow(AccountFeed account) {
        this(account, () -> LocalDate.now(FeedInfo.MARKET), null);
    }

    /**
     * @param today  the date in New York
     * @param choose gives the file for a suggested name, or null if the user changed their mind. Null to ask with the usual dialog
     */
    ExportWindow(AccountFeed account, Supplier<LocalDate> today, Function<String, Path> choose) {
        this.account = account;
        this.today = today;
        this.choose = choose != null ? choose : this::ask;
        days.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(1, MOST_DAYS, 1));
        days.setEditable(true);
        days.setPrefWidth(90);
        days.getStyleClass().add(Styles.SMALL);
        // A number that is typed counts at once, without Return. Anything else leaves the last one.
        days.getEditor().textProperty().addListener((o, old, text) -> {
            if (text.matches("\\d{1,3}") && Integer.parseInt(text) >= 1 && Integer.parseInt(text) <= MOST_DAYS) {
                days.getValueFactory().setValue(Integer.parseInt(text));
            }
        });
        days.getEditor().focusedProperty().addListener((o, was, is) -> {
            if (!is) {
                days.getEditor().setText(String.valueOf(days.getValue()));
            }
        });
        days.valueProperty().subscribe(n -> show());
        HBox choice = new HBox(8, new Label("Trading days"), days, quick("Today", 1), quick("5 days", 5), quick("20 days", 20));
        choice.setAlignment(Pos.CENTER_LEFT);

        Look.small(save);
        save.getStyleClass().add(Styles.ACCENT);
        save.setOnAction(e -> save());
        result.managedProperty().bind(result.textProperty().isNotEmpty());
        VBox all = new VBox(12, choice, range,
                Look.text("All stock trades of your Schwab account with their fees, also those placed in thinkorswim. "
                        + "Import the file in Chronicles, which leaves out the fills it already has.", Look.MUTED), save, result);
        all.setPadding(new Insets(16));
        all.setPrefWidth(WIDTH);
        Scene scene = new Scene(all);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), stage::close);
        stage.setTitle("Genesis: Export trades");
        stage.setResizable(false);
        stage.setScene(scene);
    }

    private Button quick(String text, int count) {
        Button b = new Button(text);
        Look.small(b);
        b.setOnAction(e -> days.getValueFactory().setValue(count));
        return b;
    }

    private LocalDate first() {
        return TradeFile.first(today.get(), days.getValue());
    }

    private void show() {
        LocalDate first = first();
        LocalDate last = today.get();
        range.setText(first.equals(last) ? "Today, " + DAY.format(last)
                : (first.getYear() == last.getYear() ? DAY : DAY_AND_YEAR).format(first) + " until today, " + DAY.format(last));
    }

    /** Opens it over the blotter, or brings it to the front. */
    void open(Window over) {
        show();
        if (!stage.isShowing()) {
            say("", Look.MUTED);
            stage.show();
            Look.place(stage, over);
        }
        stage.toFront();
        stage.requestFocus();
    }

    void close() {
        stage.close();
    }

    private Path ask(String name) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export trades");
        chooser.setInitialFileName(name);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        File file = chooser.showSaveDialog(stage);
        return file == null ? null : file.toPath();
    }

    private void say(String text, String color) {
        result.setText(text);
        result.setStyle(Look.textFill(color));
        stage.sizeToScene();
    }

    /** Asks for the file first, because reading many days takes long. Nothing is written if that fails. */
    private void save() {
        LocalDate first = first();
        LocalDate last = today.get();
        Path file = choose.apply(TradeFile.name(first, last));
        if (file == null) {
            return;
        }
        save.setDisable(true);
        say("Reading the trades from Schwab", Look.MUTED);
        Thread.ofVirtual().name("export").start(() -> {
            Outcome outcome = export(first, last, file);
            Platform.runLater(() -> {
                save.setDisable(false);
                say(outcome.text, outcome.color);
            });
        });
    }

    private record Outcome(String text, String color) {
    }

    private Outcome export(LocalDate first, LocalDate last, Path file) {
        BookedTrades booked;
        try {
            booked = account.booked(first, last);
        } catch (Exception e) {
            return new Outcome("Nothing was saved: " + (e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not read the trades"), Look.BAD);
        }
        int others = booked.leftOut();
        String more = others == 0 ? "" : " Left out: " + count(others, "trade") + " not in stocks, or that Schwab does not count.";
        if (booked.trades().isEmpty()) {
            return new Outcome("There are no stock trades on " + (first.equals(last) ? "this day" : "these days") + ", so nothing was saved." + more, Look.AMBER);
        }
        try {
            Files.writeString(file, TradeFile.of(booked.trades()));
        } catch (IOException e) {
            return new Outcome("Could not write " + file.getFileName() + ". Choose another place.", Look.BAD);
        }
        return new Outcome("Saved " + count(booked.trades().size(), "fill") + " to " + file.getFileName() + "." + more, others == 0 ? Look.GOOD : Look.AMBER);
    }

    private static String count(int n, String what) {
        return String.format(Locale.US, "%,d %s%s", n, what, n == 1 ? "" : "s");
    }
}
