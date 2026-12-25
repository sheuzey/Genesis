package com.heuzey.genesis.ui;

import java.util.Arrays;
import java.util.List;

/**
 * Columns that always fill the view exactly. The user can drag the dividers between them, and they
 * keep their proportions when the view changes size.
 */
final class ColumnWidths {

    private static final double GRAB = 5;

    private final double[] defaults;
    private final double[] minimums;
    /** Each column's part of the view. Adds up to 1. */
    private final double[] shares;
    private final double[] widths;
    private double view;

    ColumnWidths(double[] defaults, double[] minimums) {
        this.defaults = defaults.clone();
        this.minimums = minimums.clone();
        this.shares = new double[defaults.length];
        this.widths = new double[defaults.length];
        reset();
    }

    /** Each column's part of the view, to keep for later. */
    List<Double> shares() {
        return Arrays.stream(shares).boxed().toList();
    }

    /** Takes {@link #shares} back. Anything else is ignored. */
    void use(List<Double> kept) {
        double total = kept.stream().mapToDouble(Double::doubleValue).sum();
        if (kept.size() == shares.length && kept.stream().allMatch(s -> s > 0) && Double.isFinite(total)) {
            Arrays.setAll(shares, i -> kept.get(i) / total);
            fit(view);
        }
    }

    /** The narrowest view in which every column stays readable. */
    double minimum() {
        return Arrays.stream(minimums).sum();
    }

    void reset() {
        double total = Arrays.stream(defaults).sum();
        Arrays.setAll(shares, i -> defaults[i] / total);
        fit(view);
    }

    /** Shares out the width. A column that would get too narrow keeps its minimum, and the others give way. */
    void fit(double newView) {
        view = newView;
        if (view <= minimum()) {
            Arrays.setAll(widths, i -> minimums[i] * view / minimum());
            return;
        }
        boolean[] held = new boolean[widths.length];
        boolean again = true;
        while (again) {
            again = false;
            double space = view;
            double share = 0;
            for (int i = 0; i < widths.length; i++) {
                space -= held[i] ? minimums[i] : 0;
                share += held[i] ? 0 : shares[i];
            }
            for (int i = 0; i < widths.length; i++) {
                widths[i] = held[i] ? minimums[i] : space * shares[i] / share;
            }
            for (int i = 0; i < widths.length; i++) {
                if (!held[i] && widths[i] < minimums[i]) {
                    held[i] = true;
                    again = true;
                }
            }
        }
    }

    double left(int column) {
        double x = 0;
        for (int i = 0; i < column; i++) {
            x += widths[i];
        }
        return x;
    }

    double right(int column) {
        return left(column) + widths[column];
    }

    int dividers() {
        return widths.length - 1;
    }

    /** The column whose right edge is under the pointer, or -1. The edge of the view is not a divider. */
    int dividerAt(double x) {
        for (int i = 0; i < dividers(); i++) {
            if (Math.abs(right(i) - x) <= GRAB) {
                return i;
            }
        }
        return -1;
    }

    /** Moves the divider after a column to x. Only the columns on either side of it change. */
    void drag(int column, double x) {
        double from = left(column) + minimums[column];
        double to = right(column + 1) - minimums[column + 1];
        if (view <= 0 || to < from) {
            return;
        }
        double both = widths[column] + widths[column + 1];
        widths[column] = Math.clamp(x, from, to) - left(column);
        widths[column + 1] = both - widths[column];
        Arrays.setAll(shares, i -> widths[i] / view);
    }
}
