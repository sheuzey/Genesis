package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.connections.Connections.Line;
import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.schwab.SchwabAuth;
import javafx.application.Platform;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** Logs in to Schwab and stores the keys. There is one for all ladders. Keys and logins never leave the Keychain for the screen. */
final class ConnectionsWindow {

    private static final String BAD = "#ff7b72";
    private static final double WIDTH = 500;

    /** Something that can fail and takes a while. */
    private interface Task {
        void run() throws IOException, InterruptedException;
    }

    /** One provider: how it is doing, what can be done, and what it needs to know. */
    private static final class Card extends VBox {
        private final Circle dot = new Circle(5);
        private final Label full = Look.text("", Look.MUTED);
        private final Label result = Look.text("", Look.MUTED);
        private final List<TextField> fields;
        private final Button save;

        /** With two keys. */
        Card(String name, String about, String firstName, String secondName) {
            this(name, about, "Save keys", List.of(firstName, secondName), List.of(new PasswordField(), new PasswordField()));
        }

        Card(String name, String about, String saveName, List<String> names, List<TextField> fields) {
            super(10);
            this.fields = fields;
            save = small(saveName);
            Label title = new Label(name);
            title.getStyleClass().add(Styles.TITLE_4);
            HBox head = new HBox(9, dot, title);
            head.setAlignment(Pos.CENTER_LEFT);
            GridPane keys = new GridPane(10, 8);
            BooleanBinding empty = Bindings.createBooleanBinding(() -> fields.stream().allMatch(f -> f.getText().isEmpty()),
                    fields.stream().map(TextField::textProperty).toArray(Observable[]::new));
            for (int i = 0; i < fields.size(); i++) {
                TextField f = fields.get(i);
                keys.addRow(i, name(names.get(i)), f);
                f.setPrefColumnCount(30);
                f.getStyleClass().add(Styles.SMALL);
                f.setOnAction(e -> save.fire());
                GridPane.setHgrow(f, Priority.ALWAYS);
            }
            save.disableProperty().bind(empty);
            HBox saving = new HBox(12, save, result);
            saving.setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(head, Look.text(about, Look.MUTED), full, keys, saving);
            setPadding(new Insets(16));
            setStyle("-fx-background-color: " + Look.PANEL + "; -fx-background-radius: 8; -fx-border-color: " + Look.BORDER + "; -fx-border-radius: 8;");
        }

        private static Label name(String text) {
            Label l = new Label(text);
            l.setMinWidth(Region.USE_PREF_SIZE);
            return l;
        }

        String typed(int field) {
            return fields.get(field).getText();
        }

        void clear() {
            fields.forEach(TextField::clear);
        }

        void show(Line line, boolean stored) {
            dot.setStyle("-fx-fill: " + ConnectionsButton.color(line.light()) + ";");
            full.setText(line.full());
            full.setStyle(Look.textFill(ConnectionsButton.textColor(line.light())));
            fields.forEach(f -> f.setPromptText(stored ? "Stored. Type to replace it" : f instanceof PasswordField ? "Paste it here" : ""));
        }
    }

    private final Stage stage = new Stage();
    private final Connections connections;
    private final Card schwab = new Card("Schwab", "Prices on the ladder, your position and your orders", "App key", "App secret");
    private final Card alpaca;
    private final Card databento = new Card("Databento", "Live trades, the quotes of every exchange and halts. Needs the Standard plan, and one connection of its ten for each stock.",
            "Save key", List.of("Key"), List.of(new PasswordField()));
    private final Card marketNews = new Card("MarketNewsAPI", "Optional. Press releases from Business Wire, PR Newswire, GlobeNewswire and others, and articles from "
            + "many publishers, as they come out. It costs $15 a month after a trial of 7 days. Get the key at marketnewsapi.com.",
            "Save key", List.of("Key"), List.of(new PasswordField()));
    private final Card sec = new Card("SEC", "Optional. Company filings in the news. The service is free, but the SEC asks every program for an email address "
            + "to write to if it causes trouble. Genesis sends yours to the SEC with each request, and to nobody else.",
            "Save email", List.of("Email"), List.of(new TextField()));
    private final Button logIn = new Button("Log in to Schwab");
    private final Label loginResult = Look.text("", Look.MUTED);
    private final PasswordField address = new PasswordField();
    private final VBox waiting = new VBox(10);
    private boolean loggingIn;

    ConnectionsWindow(Connections connections) {
        this.connections = connections;
        alpaca = new Card("Alpaca", connections.usesDatabento() ? "Older candles and news articles. The free plan is enough."
                : "Trades in Time & Sales, older candles and news articles", "Key ID", "Secret key");
        alpaca.save.setOnAction(e -> save(alpaca, () -> connections.saveAlpacaKeys(alpaca.typed(0), alpaca.typed(1))));
        databento.save.setOnAction(e -> save(databento, () -> connections.saveDatabentoKey(databento.typed(0))));
        marketNews.save.setOnAction(e -> save(marketNews, () -> connections.saveMarketNewsKey(marketNews.typed(0))));
        sec.save.setOnAction(e -> save(sec, () -> connections.saveContact(sec.typed(0))));
        VBox cards = new VBox(14);
        if (connections.usesSchwab()) {
            schwab();
            cards.getChildren().add(schwab);
        }
        if (connections.usesDatabento()) {
            cards.getChildren().add(databento);
        }
        cards.getChildren().add(alpaca);
        cards.setPrefWidth(WIDTH);
        // Side by side, because all of them in one column are too tall for a small screen.
        HBox columns = new HBox(14, cards);
        if (connections.usesNews()) {
            VBox extras = new VBox(14, marketNews, sec);
            extras.setPrefWidth(WIDTH);
            columns.getChildren().add(extras);
        }
        VBox all = new VBox(14, columns, Look.text("Keys, logins and the email address are stored in the macOS Keychain on this Mac.", Look.MUTED));
        all.setPadding(new Insets(16));
        Scene scene = new Scene(all);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), stage::close);
        stage.setTitle("Genesis: Connections");
        stage.setResizable(false);
        stage.setScene(scene);
        stage.setOnHidden(e -> {
            // Nothing typed stays behind.
            List.of(schwab, databento, alpaca, marketNews, sec).forEach(Card::clear);
            address.clear();
            connections.cancelLogin();
        });
        update();
    }

    private void schwab() {
        schwab.save.setOnAction(e -> save(schwab, () -> connections.saveSchwabKeys(schwab.typed(0), schwab.typed(1))));
        logIn.setOnAction(e -> logIn());
        HBox row = new HBox(12, logIn, loginResult);
        row.setAlignment(Pos.CENTER_LEFT);

        address.setPromptText("https://127.0.0.1:8182/?code=…");
        address.getStyleClass().add(Styles.SMALL);
        HBox.setHgrow(address, Priority.ALWAYS);
        Button use = small("Use address");
        use.disableProperty().bind(address.textProperty().isEmpty());
        use.setOnAction(e -> {
            try {
                connections.paste(address.getText());
                show(loginResult, "Finishing the login", Look.MUTED);
            } catch (IOException x) {
                show(loginResult, x.getMessage(), BAD);
            }
            address.clear();
        });
        address.setOnAction(e -> use.fire());
        Button cancel = small("Cancel");
        cancel.setOnAction(e -> connections.cancelLogin());
        HBox paste = new HBox(8, address, use, cancel);
        paste.setAlignment(Pos.CENTER_LEFT);
        waiting.getChildren().addAll(
                Look.text("1.  Log in on Schwab's page in your browser and approve Genesis. Your password goes only to Schwab.", Look.TEXT),
                Look.text("2.  The browser then warns about the certificate of 127.0.0.1. That is Genesis on this Mac: choose to continue anyway.", Look.TEXT),
                Look.text("If that page does not load, copy its full address and paste it here:", Look.MUTED), paste);
        waiting.setPadding(new Insets(0, 0, 6, 0));
        waiting(false);

        Button copy = small("Copy");
        copy.setOnAction(e -> {
            ClipboardContent c = new ClipboardContent();
            c.putString(SchwabAuth.CALLBACK);
            Clipboard.getSystemClipboard().setContent(c);
            copy.setText("Copied");
        });
        HBox callback = new HBox(8, Look.text("Callback URL to register with Schwab:  " + SchwabAuth.CALLBACK, Look.MUTED), copy);
        callback.setAlignment(Pos.CENTER_LEFT);
        schwab.getChildren().addAll(3, List.of(row, waiting));
        schwab.getChildren().add(callback);
    }

    private static Button small(String text) {
        Button b = new Button(text);
        b.getStyleClass().add(Styles.SMALL);
        b.setMinWidth(Region.USE_PREF_SIZE);
        return b;
    }

    private static void show(Label label, String text, String color) {
        label.setText(text);
        label.setStyle(Look.textFill(color));
    }

    private void logIn() {
        loggingIn = true;
        waiting(true);
        show(loginResult, "Waiting for your browser", Look.MUTED);
        run(connections::logIn, problem -> {
            loggingIn = false;
            waiting(false);
            show(loginResult, problem == null ? "Logged in" : problem, problem == null ? Look.GOOD : BAD);
        });
    }

    private void waiting(boolean on) {
        waiting.setVisible(on);
        waiting.setManaged(on);
        address.clear();
        update();
        stage.sizeToScene();
    }

    private void save(Card card, Task task) {
        show(card.result, "Saving", Look.MUTED);
        run(task, problem -> {
            show(card.result, problem == null ? "Saved" : problem, problem == null ? Look.GOOD : BAD);
            if (problem == null) {
                card.clear();
                card.requestFocus();
            }
        });
    }

    /** Runs off the UI thread, then reports back on it: null if it worked, else what went wrong. */
    private static void run(Task task, Consumer<String> then) {
        Thread.ofVirtual().start(() -> {
            String problem = null;
            try {
                task.run();
            } catch (CancellationException e) {
                problem = "Cancelled";
            } catch (IOException e) {
                problem = e.getMessage() == null ? "Could not connect" : e.getMessage();
            } catch (Exception e) {
                problem = "Something went wrong: " + e.getClass().getSimpleName();
            }
            String result = problem;
            Platform.runLater(() -> then.accept(result));
        });
    }

    /** Opens it centered over a ladder, or brings it to the front. */
    void open(Window over) {
        update();
        if (!stage.isShowing()) {
            show(loginResult, "", Look.MUTED);
            List.of(schwab, databento, alpaca, marketNews, sec).forEach(c -> show(c.result, "", Look.MUTED));
            stage.show();
            // A key field in focus hides that its key is stored.
            if (connections.usesSchwab() && connections.hasSchwabKeys()) {
                logIn.requestFocus();
            } else if (!connections.usesSchwab() && connections.hasAlpacaKeys()) {
                stage.getScene().getRoot().requestFocus();
            }
            Look.place(stage, over);
        }
        stage.toFront();
        stage.requestFocus();
    }

    void close() {
        stage.close();
    }

    /** Called often, to keep up with the connections. */
    void update() {
        alpaca.show(connections.alpaca(), connections.hasAlpacaKeys());
        if (connections.usesDatabento()) {
            databento.show(connections.databento(), connections.hasDatabentoKey());
        }
        if (connections.usesNews()) {
            marketNews.show(connections.marketNews(), connections.hasMarketNewsKey());
            sec.show(connections.sec(), connections.hasContact());
        }
        if (connections.usesSchwab()) {
            schwab.show(connections.schwab(), connections.hasSchwabKeys());
            logIn.setDisable(loggingIn || !connections.hasSchwabKeys());
            boolean needed = connections.schwab().light() == Connections.Light.ACTION;
            logIn.setText(needed ? "Log in to Schwab" : "Log in again");
            if (needed != logIn.getStyleClass().contains(Styles.ACCENT)) {
                Styles.toggleStyleClass(logIn, Styles.ACCENT);
            }
        }
    }
}
