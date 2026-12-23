package com.heuzey.genesis.ui;

import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.layout.Region;

import java.util.ArrayList;
import java.util.List;

/**
 * A row of controls that continues on more lines when it runs out of width. Items marked as right
 * sit against the right edge, unless they start a line.
 */
final class FlowBar extends Region {

    private static final double LINE_GAP = 6;

    private record Line(List<Node> nodes, double width, double height) {
    }

    private final double gap;
    private Node firstRight;
    private Node stretched;

    FlowBar(double gap, Insets padding) {
        this.gap = gap;
        setPadding(padding);
    }

    FlowBar left(Node... nodes) {
        getChildren().addAll(nodes);
        return this;
    }

    /** Call this after {@link #left}. */
    FlowBar right(Node... nodes) {
        if (firstRight == null) {
            firstRight = nodes[0];
        }
        getChildren().addAll(nodes);
        return this;
    }

    /** Adds a last item that takes whatever is left of its line. */
    FlowBar stretch(Node node) {
        stretched = node;
        getChildren().add(node);
        return this;
    }

    private List<Line> lines(double available) {
        List<Line> lines = new ArrayList<>();
        List<Node> nodes = new ArrayList<>();
        double x = 0;
        double height = 0;
        for (Node n : getManagedChildren()) {
            double w = width(n, available);
            if (!nodes.isEmpty() && x + gap + w > available + 0.5) {
                lines.add(new Line(nodes, x, height));
                nodes = new ArrayList<>();
                x = 0;
                height = 0;
            }
            x += (nodes.isEmpty() ? 0 : gap) + w;
            height = Math.max(height, snapSizeY(n.prefHeight(-1)));
            nodes.add(n);
        }
        if (!nodes.isEmpty()) {
            lines.add(new Line(nodes, x, height));
        }
        return lines;
    }

    private double width(Node n, double available) {
        return Math.min(available, snapSizeX(n.prefWidth(-1)));
    }

    private double sides() {
        return snappedLeftInset() + snappedRightInset();
    }

    @Override
    public Orientation getContentBias() {
        return Orientation.HORIZONTAL;
    }

    @Override
    protected double computeMinWidth(double height) {
        return sides() + getManagedChildren().stream().mapToDouble(n -> snapSizeX(n.minWidth(-1))).max().orElse(0);
    }

    @Override
    protected double computePrefWidth(double height) {
        return sides() + lines(Double.MAX_VALUE).stream().mapToDouble(Line::width).sum();
    }

    @Override
    protected double computePrefHeight(double width) {
        List<Line> lines = lines(width < 0 ? Double.MAX_VALUE : width - sides());
        return snappedTopInset() + snappedBottomInset() + lines.stream().mapToDouble(Line::height).sum()
                + LINE_GAP * Math.max(0, lines.size() - 1);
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
        double y = snappedTopInset();
        for (Line line : lines(available)) {
            double x = snappedLeftInset();
            double spare = Math.max(0, available - line.width);
            boolean first = true;
            for (Node n : line.nodes) {
                double w = width(n, available);
                if (n == firstRight) {
                    // On a line of its own it starts at the left, where the eye goes first.
                    x += first ? 0 : spare;
                }
                if (n == stretched) {
                    w += spare;
                }
                layoutInArea(n, x, y, w, line.height, 0, HPos.LEFT, VPos.CENTER);
                x += w + gap;
                first = false;
            }
            y += line.height + LINE_GAP;
        }
    }
}
