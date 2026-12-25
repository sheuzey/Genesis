package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Study;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;

/** Switches the studies of one chart on and off. It stays open for the next click. */
final class StudyMenu extends MenuButton {

    /** Averages that are always offered. */
    private static final List<Integer> LENGTHS = List.of(9, 20, 50, 200);
    private static final String[] OTHERS = {"#8957e5", "#2ea8a8", "#a8763e"};

    private final List<Study> chosen;
    private final Consumer<List<Study>> change;
    /** Every average that was offered so far, so that one can be switched on again. */
    private final TreeSet<Integer> lengths = new TreeSet<>(LENGTHS);

    StudyMenu(List<Study> chosen, Consumer<List<Study>> change) {
        super("Studies");
        this.chosen = new ArrayList<>(chosen);
        this.change = change;
        Look.small(this);
        // The theme has no small size for this kind of button.
        setStyle("-fx-font-size: 11; -fx-padding: 0 2 0 0;");
        chosen.stream().filter(s -> s.kind() == Study.Kind.EMA).forEach(s -> lengths.add(s.length()));
        fill();
    }

    /** The same study always has the same color. */
    static String color(Study s) {
        return switch (s.kind()) {
            case VOLUME, MACD -> Look.MUTED;
            case VWAP -> "#db61a2";
            case EMA -> switch (s.length()) {
                case 9 -> "#388bfd";
                case 20 -> "#db6d28";
                case 50 -> "#2aa7b3";
                case 200 -> Look.TEXT;
                default -> OTHERS[s.length() % OTHERS.length];
            };
        };
    }

    private void fill() {
        getItems().clear();
        for (Study s : List.of(Study.VOLUME, Study.VWAP, Study.MACD)) {
            getItems().add(check(s));
        }
        getItems().add(new SeparatorMenuItem());
        lengths.forEach(length -> getItems().add(check(Study.ema(length))));
        getItems().add(adder());
    }

    private CustomMenuItem check(Study s) {
        CheckBox box = new CheckBox(s.label());
        box.setSelected(chosen.contains(s));
        if (s.kind() == Study.Kind.EMA || s.kind() == Study.Kind.VWAP) {
            box.setGraphic(new Rectangle(12, 3, Color.web(color(s))));
        }
        box.setOnAction(e -> set(s, box.isSelected()));
        return new CustomMenuItem(box, false);
    }

    private CustomMenuItem adder() {
        TextField length = new TextField();
        length.setPromptText("Length");
        length.setPrefColumnCount(4);
        Button add = new Button("Add");
        Look.small(add);
        Runnable run = () -> {
            Study s = Study.of("EMA " + length.getText().strip());
            if (s == null) {
                length.setText("");
                length.setPromptText("2 to " + Study.MOST);
                return;
            }
            lengths.add(s.length());
            set(s, true);
            fill();
        };
        add.setOnAction(e -> run.run());
        length.setOnAction(e -> run.run());
        HBox row = new HBox(6, new Label("EMA"), length, add);
        row.setAlignment(Pos.CENTER_LEFT);
        return new CustomMenuItem(row, false);
    }

    private void set(Study s, boolean on) {
        chosen.remove(s);
        if (on) {
            chosen.add(s);
        }
        chosen.sort(Comparator.comparing(Study::kind).thenComparing(Study::length));
        change.accept(List.copyOf(chosen));
    }
}
