package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.Timeframe;
import javafx.scene.control.MenuButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;

import java.util.function.Consumer;

/** How far back one chart goes. Each timeframe has its own choices, and keeps what was picked for it. */
final class SpanMenu extends MenuButton {

    private final Consumer<Span> pick;
    private Timeframe timeframe;

    SpanMenu(ChartSetup setup, Consumer<Span> pick) {
        this.pick = pick;
        Look.menu(this);
        setTooltip(new Tooltip("How far back this chart goes. Drag the bar below it to move through that time"));
        show(setup);
    }

    void show(ChartSetup setup) {
        setText(setup.span().label());
        if (setup.timeframe() != timeframe) {
            timeframe = setup.timeframe();
            ToggleGroup one = new ToggleGroup();
            getItems().setAll(Span.choices(timeframe).stream().map(s -> {
                RadioMenuItem item = new RadioMenuItem(s.label());
                item.setUserData(s);
                item.setToggleGroup(one);
                item.setOnAction(e -> {
                    setText(s.label());
                    pick.accept(s);
                });
                return item;
            }).toList());
        }
        getItems().forEach(i -> ((RadioMenuItem) i).setSelected(i.getUserData() == setup.span()));
    }
}
