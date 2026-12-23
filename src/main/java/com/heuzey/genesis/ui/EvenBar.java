package com.heuzey.genesis.ui;

import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;

import java.util.List;

/** Buttons of equal width that fill the bar. When they no longer fit on one line they split into even lines. */
final class EvenBar extends Region {

    private static final double GAP = 6;

    EvenBar(Insets padding, List<Button> buttons) {
        setPadding(padding);
        getChildren().addAll(buttons);
    }

    private double widest() {
        return getManagedChildren().stream().mapToDouble(n -> snapSizeX(n.prefWidth(-1))).max().orElse(0);
    }

    private double tallest() {
        return getManagedChildren().stream().mapToDouble(n -> snapSizeY(n.prefHeight(-1))).max().orElse(0);
    }

    private double sides() {
        return snappedLeftInset() + snappedRightInset();
    }

    /** The most per line that fit, out of the numbers that leave no line part full. */
    private int perLine(double available) {
        int count = getManagedChildren().size();
        for (int n = count; n > 1; n--) {
            if (count % n == 0 && n * widest() + (n - 1) * GAP <= available + 0.5) {
                return n;
            }
        }
        return 1;
    }

    @Override
    public Orientation getContentBias() {
        return Orientation.HORIZONTAL;
    }

    @Override
    protected double computeMinWidth(double height) {
        return sides() + widest();
    }

    @Override
    protected double computePrefWidth(double height) {
        int count = getManagedChildren().size();
        return sides() + count * widest() + (count - 1) * GAP;
    }

    @Override
    protected double computePrefHeight(double width) {
        int count = getManagedChildren().size();
        int lines = width < 0 ? 1 : count / perLine(width - sides());
        return snappedTopInset() + snappedBottomInset() + lines * tallest() + (lines - 1) * GAP;
    }

    @Override
    protected double computeMinHeight(double width) {
        return computePrefHeight(width);
    }

    @Override
    protected double computeMaxHeight(double width) {
        return computePrefHeight(width);
    }

    @Override
    protected void layoutChildren() {
        double available = getWidth() - sides();
        int perLine = perLine(available);
        double cell = (available - (perLine - 1) * GAP) / perLine;
        double height = tallest();
        List<Node> nodes = getManagedChildren();
        for (int i = 0; i < nodes.size(); i++) {
            layoutInArea(nodes.get(i), snappedLeftInset() + i % perLine * (cell + GAP),
                    snappedTopInset() + i / perLine * (height + GAP), cell, height, 0, HPos.LEFT, VPos.CENTER);
        }
    }
}
