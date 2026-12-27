package com.heuzey.genesis.ui;

import atlantafx.base.theme.Styles;
import com.heuzey.genesis.launch.JavaOptions;
import com.heuzey.genesis.launch.JavaSettings;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.io.IOException;
import java.util.stream.LongStream;

/** How much memory Java may take, and its other options, from the next launch on. There is one for all ladders. */
final class JavaWindow {

    private static final double WIDTH = 560;

    private final JavaSettings settings;
    private final Stage stage = new Stage();
    private final ComboBox<Long> minimum = sizes();
    private final ComboBox<Long> target = sizes();
    private final ComboBox<Long> maximum = sizes();
    private final TextField more = new TextField();
    private final Button save = new Button("Save");
    private final Button usual = new Button("Restore defaults");
    private final Label result = Look.text("", Look.MUTED);
    private final Label now = Look.text("", Look.MUTED);
    private final Label restart = Look.text("Quit Genesis (Cmd+Q) and open it again to use the saved settings.", Look.AMBER);

    JavaWindow(JavaSettings settings) {
        this.settings = settings;
        GridPane sizes = new GridPane(14, 10);
        sizes.addRow(0, new Label("Minimum"), minimum, Look.text("Taken at the start, and kept (-Xms)", Look.MUTED));
        sizes.addRow(1, new Label("Target"), target, Look.text("Genesis cleans up to stay below it (SoftMaxHeapSize). Too little costs processor time", Look.MUTED));
        sizes.addRow(2, new Label("Maximum"), maximum, Look.text("Never goes past it (-Xmx)", Look.MUTED));
        sizes.getColumnConstraints().addAll(new ColumnConstraints(70), new ColumnConstraints(105), new ColumnConstraints(WIDTH - 235));

        more.getStyleClass().add(Styles.SMALL);
        more.setPromptText("Such as -XX:ZUncommitDelay=60 -Xlog:gc");
        more.setOnAction(e -> save.fire());
        Look.small(save, usual);
        save.getStyleClass().add(Styles.ACCENT);
        save.setOnAction(e -> save(JavaOptions.of(minimum.getValue(), target.getValue(), maximum.getValue(), more.getText())));
        usual.setOnAction(e -> save(JavaOptions.USUAL));
        HBox buttons = new HBox(8, save, usual);
        buttons.setAlignment(Pos.CENTER_LEFT);
        restart.managedProperty().bind(restart.visibleProperty());
        result.managedProperty().bind(result.textProperty().isNotEmpty());

        VBox all = new VBox(12, title("Memory for Java"), sizes,
                Look.text("This is only Java's own part. The chip icon in the top bar shows all that Genesis takes, with the graphics and charts.", Look.MUTED),
                title("Other Java options"), more, buttons, result, now, restart);
        all.setPadding(new Insets(16));
        all.setPrefWidth(WIDTH);
        Scene scene = new Scene(all);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN), stage::close);
        stage.setTitle("Genesis: Java settings");
        stage.setResizable(false);
        stage.setScene(scene);
    }

    private static Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add(Styles.TITLE_4);
        return l;
    }

    private static ComboBox<Long> sizes() {
        ComboBox<Long> box = new ComboBox<>();
        box.getStyleClass().add(Styles.SMALL);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setConverter(new StringConverter<>() {
            @Override
            public String toString(Long megabytes) {
                return megabytes == null ? "" : size(megabytes);
            }

            @Override
            public Long fromString(String text) {
                throw new UnsupportedOperationException("Sizes are picked, not typed");
            }
        });
        return box;
    }

    private static String size(long megabytes) {
        return megabytes % 1024 == 0 && megabytes > 0 ? megabytes / 1024 + " GB" : megabytes + " MB";
    }

    /** Doubles from the first to the last, as far as the Mac has it. The file can have others, and they stay. */
    private static void fill(ComboBox<Long> box, long first, long last, long chosen) {
        long most = Math.min(last, JavaSettings.installed());
        box.getItems().setAll(LongStream.concat(LongStream.iterate(first, n -> n <= most, n -> n * 2), LongStream.of(chosen)).distinct().sorted().boxed().toList());
        box.setValue(chosen);
    }

    /** Opens it over a ladder, or brings it to the front. */
    void open(Window over) {
        if (!stage.isShowing()) {
            say("", Look.MUTED);
            show();
            stage.show();
            stage.getScene().getRoot().requestFocus();
            Look.place(stage, over);
        }
        stage.toFront();
        stage.requestFocus();
    }

    void close() {
        stage.close();
    }

    private void show() {
        JavaOptions chosen = settings.chosen();
        fill(minimum, 32, 4_096, chosen.minimum());
        fill(target, 128, 8_192, chosen.target());
        fill(maximum, 512, 32_768, chosen.maximum());
        more.setText(String.join(" ", chosen.more()));
        JavaOptions running = settings.running();
        now.setText("In use now: minimum " + size(running.minimum()) + ", target " + size(running.target()) + ", maximum " + size(running.maximum()));
        restart.setVisible(settings.needsRestart());
        stage.sizeToScene();
    }

    private void say(String text, String color) {
        result.setText(text);
        result.setStyle(Look.textFill(color));
    }

    /** Trying them out starts another Java, so this happens beside the UI thread. */
    private void save(JavaOptions options) {
        say("Checking that Java starts with these", Look.MUTED);
        busy(true);
        Thread.ofVirtual().start(() -> {
            String problem = null;
            try {
                settings.save(options);
            } catch (IOException e) {
                problem = e.getMessage() == null ? "Not saved" : e.getMessage();
            } catch (InterruptedException e) {
                problem = "Not saved";
            }
            String result = problem;
            Platform.runLater(() -> {
                busy(false);
                say(result == null ? "Saved" : result, result == null ? Look.GOOD : Look.BAD);
                if (result == null) {
                    show();
                }
                stage.sizeToScene();
            });
        });
    }

    private void busy(boolean on) {
        save.setDisable(on);
        usual.setDisable(on);
    }
}
