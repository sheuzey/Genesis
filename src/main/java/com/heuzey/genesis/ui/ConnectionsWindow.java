package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.login.Connections;
import com.heuzey.genesis.login.Connections.Line;
import com.heuzey.genesis.schwab.SchwabAuth;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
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
import java.util.concurrent.CancellationException;

/** Logs in to Schwab and stores the keys. There is one for all ladders. Keys and logins never leave the Keychain for the screen. */
final class ConnectionsWindow {

    private static final String MUTED = "#8b949e";
    private static final String BAD = "#ff7b72";
    private static final String GOOD = "#3fb950";

    /** Something that can fail and takes a while. */
    private interface Task {
        void run() throws IOException, InterruptedException;
    }

    /** One provider: how it is doing, what can be done, and its two keys. */
    private static final class Card extends VBox {
        private final Circle dot = new Circle(5);
        private final Label full = text("", MUTED);
        private final Label result = text("", MUTED);
        private final PasswordField first = new PasswordField();
        private final PasswordField second = new PasswordField();
        private final Button save = small("Save keys");

        Card(String name, String about, String firstName, String secondName) {
            super(10);
            Label title = new Label(name);
            title.getStyleClass().add(Styles.TITLE_4);
            HBox head = new HBox(9, dot, title);
            head.setAlignment(Pos.CENTER_LEFT);
            GridPane keys = new GridPane(10, 8);
            keys.addRow(0, name(firstName), first);
            keys.addRow(1, name(secondName), second);
            for (PasswordField f : new PasswordField[]{first, second}) {
                f.setPrefColumnCount(30);
                f.getStyleClass().add(Styles.SMALL);
                f.setOnAction(e -> save.fire());
                GridPane.setHgrow(f, Priority.ALWAYS);
            }
            save.disableProperty().bind(first.textProperty().isEmpty().and(second.textProperty().isEmpty()));
            HBox saving = new HBox(12, save, result);
            saving.setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(head, text(about, MUTED), full, keys, saving);
            setPadding(new Insets(16));
            setStyle("-fx-background-color: #161b22; -fx-background-radius: 8; -fx-border-color: #30363d; -fx-border-radius: 8;");
        }

        private static Label name(String text) {
            Label l = new Label(text);
            l.setMinWidth(Region.USE_PREF_SIZE);
            return l;
        }

        void show(Line line, boolean stored) {
            dot.setStyle("-fx-fill: " + ConnectionsButton.color(line.light()) + ";");
            full.setText(line.full());
            full.setStyle("-fx-text-fill: " + (line.light() == Connections.Light.ACTION ? ConnectionsButton.color(line.light()) : "#c9d1d9") + ";");
            for (PasswordField f : new PasswordField[]{first, second}) {
                f.setPromptText(stored ? "Stored. Type to replace it" : "Paste it here");
            }
        }
    }

    private final Stage stage = new Stage();
    private final Connections connections;
    private final Card schwab = new Card("Schwab", "Prices on the ladder, your position and your orders", "App key", "App secret");
    private final Card alpaca = new Card("Alpaca", "Trades in Time & Sales", "Key ID", "Secret key");
    private final Button logIn = new Button("Log in to Schwab");
    private final Label loginResult = text("", MUTED);
    private final PasswordField address = new PasswordField();
    private final VBox waiting = new VBox(10);
    private boolean loggingIn;

    ConnectionsWindow(Connections connections) {
        this.connections = connections;
        alpaca.save.setOnAction(e -> save(alpaca, () -> connections.saveAlpacaKeys(alpaca.first.getText(), alpaca.second.getText())));
        VBox cards = new VBox(14);
        if (connections.usesSchwab()) {
            schwab();
            cards.getChildren().add(schwab);
        }
        cards.getChildren().addAll(alpaca, text("Keys and logins are stored in the macOS Keychain on this Mac.", MUTED));
        cards.setPadding(new Insets(16));
        cards.setPrefWidth(560);
        Scene scene = new Scene(cards);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), stage::close);
        stage.setTitle("Genesis: Connections");
        stage.setResizable(false);
        stage.setScene(scene);
        stage.setOnHidden(e -> {
            // Nothing typed stays behind.
            for (PasswordField f : new PasswordField[]{schwab.first, schwab.second, alpaca.first, alpaca.second, address}) {
                f.clear();
            }
            connections.cancelLogin();
        });
        update();
    }

    private void schwab() {
        schwab.save.setOnAction(e -> save(schwab, () -> connections.saveSchwabKeys(schwab.first.getText(), schwab.second.getText())));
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
                show(loginResult, "Finishing the login", MUTED);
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
                text("1.  Log in on Schwab's page in your browser and approve Genesis. Your password goes only to Schwab.", "#c9d1d9"),
                text("2.  The browser then warns about the certificate of 127.0.0.1. That is Genesis on this Mac: choose to continue anyway.", "#c9d1d9"),
                text("If that page does not load, copy its full address and paste it here:", MUTED), paste);
        waiting.setPadding(new Insets(0, 0, 6, 0));
        waiting(false);

        Button copy = small("Copy");
        copy.setOnAction(e -> {
            ClipboardContent c = new ClipboardContent();
            c.putString(SchwabAuth.CALLBACK);
            Clipboard.getSystemClipboard().setContent(c);
            copy.setText("Copied");
        });
        HBox callback = new HBox(8, text("Callback URL to register with Schwab:  " + SchwabAuth.CALLBACK, MUTED), copy);
        callback.setAlignment(Pos.CENTER_LEFT);
        schwab.getChildren().addAll(3, java.util.List.of(row, waiting));
        schwab.getChildren().add(callback);
    }

    private static Label text(String text, String color) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        l.setStyle("-fx-text-fill: " + color + ";");
        return l;
    }

    private static Button small(String text) {
        Button b = new Button(text);
        b.getStyleClass().add(Styles.SMALL);
        b.setMinWidth(Region.USE_PREF_SIZE);
        return b;
    }

    private static void show(Label label, String text, String color) {
        label.setText(text);
        label.setStyle("-fx-text-fill: " + color + ";");
    }

    private void logIn() {
        loggingIn = true;
        waiting(true);
        show(loginResult, "Waiting for your browser", MUTED);
        run(connections::logIn, problem -> {
            loggingIn = false;
            waiting(false);
            show(loginResult, problem == null ? "Logged in" : problem, problem == null ? GOOD : BAD);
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
        show(card.result, "Saving", MUTED);
        run(task, problem -> {
            show(card.result, problem == null ? "Saved" : problem, problem == null ? GOOD : BAD);
            if (problem == null) {
                card.first.clear();
                card.second.clear();
                card.requestFocus();
            }
        });
    }

    /** Runs off the UI thread, then reports back on it: null if it worked, else what went wrong. */
    private static void run(Task task, java.util.function.Consumer<String> then) {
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
            show(loginResult, "", MUTED);
            show(schwab.result, "", MUTED);
            show(alpaca.result, "", MUTED);
            stage.show();
            // A key field in focus hides that its key is stored.
            if (connections.usesSchwab() && connections.hasSchwabKeys()) {
                logIn.requestFocus();
            } else if (!connections.usesSchwab() && connections.hasAlpacaKeys()) {
                stage.getScene().getRoot().requestFocus();
            }
            stage.setX(over.getX() + (over.getWidth() - stage.getWidth()) / 2);
            stage.setY(over.getY() + 60);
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
