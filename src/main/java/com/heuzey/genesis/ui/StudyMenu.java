package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.Study;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** Switches the studies of one chart on and off. It stays open for the next click. */
final class StudyMenu extends MenuButton {

    /** Averages that are always offered. */
    private static final List<Integer> LENGTHS = List.of(9, 20, 50, 200);
    private static final String[] OTHERS = {"#8957e5", "#2ea8a8", "#a8763e"};

    private final List<Study> chosen;
    private final Consumer<List<Study>> change;
    /** Every average that was offered so far, so that one can be switched on again. */
    private final TreeSet<Integer> lengths = new TreeSet<>(LENGTHS);

    /** How thick the line of the VWAP is. */
    private final StepBox thickness = new StepBox("Thickness", 1, 1, "pixel", this::thicker).least(1)
            .help("How thick the line of the VWAP is on this chart, in pixels");
    private final IntConsumer onVwapWidth;
    private final CheckBox keyLevels = new CheckBox("Key levels");
    private final CheckBox trades = new CheckBox("Your trades");
    private int width;

    /** Brings back the pivot levels that the user removed. */
    private final Button again = new Button();

    private final Drawings drawings;

    /** @param symbol gives the stock of the chart, or null */
    StudyMenu(ChartSetup setup, Drawings drawings, Supplier<String> symbol, Consumer<List<Study>> change, IntConsumer onVwapWidth) {
        super("Studies");
        this.chosen = new ArrayList<>(setup.studies());
        this.change = change;
        this.drawings = drawings;
        Look.menu(this);
        width = setup.vwapWidth();
        this.onVwapWidth = onVwapWidth;
        // An empty box means nothing, so it does not stay.
        setOnShowing(e -> {
            thickness.value(width);
            // It can have been switched on another chart.
            keyLevels.setSelected(drawings.showsKeyLevels());
            trades.setSelected(drawings.showsTrades());
            int removed = symbol.get() == null ? 0 : drawings.hiddenPivots(symbol.get()).size();
            again.setText("Bring back " + removed);
            again.setVisible(removed > 0);
        });
        Look.small(again);
        again.setVisible(false);
        again.managedProperty().bind(again.visibleProperty());
        again.setTooltip(new Tooltip("Show the pivot levels of this stock again that you moved or removed. Your own levels stay."));
        again.setOnAction(e -> {
            drawings.showPivots(symbol.get());
            again.setVisible(false);
        });
        keyLevels.setGraphic(new Rectangle(12, 3, Color.web(Look.KEY_LEVEL)));
        keyLevels.setTooltip(new Tooltip("""
                The highest and the lowest price of the candles in view, which change as you scroll and zoom.
                Also the high and low of pre-market, the high of today and the close of the day before.
                On all charts, and on the ladders without those of the view."""));
        keyLevels.setOnAction(e -> drawings.showKeyLevels(keyLevels.isSelected()));
        trades.setGraphic(new Polygon(1, 9, 6, 0, 11, 9));
        trades.getGraphic().setStyle("-fx-fill: " + Look.GOOD + ";");
        trades.setTooltip(new Tooltip("An arrow where you bought or sold today. On all charts."));
        trades.setOnAction(e -> drawings.showTrades(trades.isSelected()));
        chosen.stream().filter(s -> s.kind() == Study.Kind.EMA).forEach(s -> lengths.add(s.length()));
        fill();
    }

    /** The same study always has the same color. */
    static String color(Study s) {
        return switch (s.kind()) {
            case VOLUME, MACD, HALT_BANDS -> Look.MUTED;
            case VWAP -> "#db61a2";
            case PIVOTS -> Look.PIVOT;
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
        for (Study s : Study.SINGLE) {
            getItems().add(switch (s.kind()) {
                case VWAP -> row(s, thickness);
                case PIVOTS -> row(s, again);
                default -> new CustomMenuItem(check(s), false);
            });
        }
        getItems().add(new CustomMenuItem(keyLevels, false));
        getItems().add(new CustomMenuItem(trades, false));
        getItems().add(new SeparatorMenuItem());
        lengths.forEach(length -> getItems().add(new CustomMenuItem(check(Study.ema(length)), false)));
        getItems().add(adder());
    }

    private void thicker() {
        int typed = (int) thickness.value();
        if (typed > 0 && typed != width) {
            width = typed;
            onVwapWidth.accept(typed);
        }
    }

    private CustomMenuItem row(Study s, Node beside) {
        HBox row = new HBox(14, check(s), beside);
        row.setAlignment(Pos.CENTER_LEFT);
        return new CustomMenuItem(row, false);
    }

    private CheckBox check(Study s) {
        CheckBox box = new CheckBox(s.label());
        box.setSelected(chosen.contains(s));
        if (s.kind() != Study.Kind.VOLUME && s.kind() != Study.Kind.MACD) {
            box.setGraphic(new Rectangle(12, 3, Color.web(color(s))));
        }
        if (s.kind() == Study.Kind.PIVOTS) {
            box.setTooltip(new Tooltip("""
                    The high and the low of this chart, and the prices between them where the stock stopped or turned.
                    Genesis finds them by itself, always at the high or the low of a candle.
                    Drag one to make it a level of your own, or point at it for the × that removes it."""));
        }
        box.setOnAction(e -> set(s, box.isSelected()));
        return box;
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
