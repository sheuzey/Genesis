package com.heuzey.genesis.ui;

/** Column widths the user can drag. Moving one divider shifts the columns to its right. */
final class ColumnWidths {

    private static final double GRAB = 5;

    private final double[] defaults;
    private final double[] minimums;
    private final double[] widths;

    ColumnWidths(double[] defaults, double[] minimums) {
        this.defaults = defaults.clone();
        this.minimums = minimums.clone();
        this.widths = defaults.clone();
    }

    int count() {
        return widths.length;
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

    /** The column whose right edge is under the pointer, or -1. */
    int dividerAt(double x) {
        for (int i = 0; i < widths.length; i++) {
            if (Math.abs(right(i) - x) <= GRAB) {
                return i;
            }
        }
        return -1;
    }

    /** Moves a column's right edge to x, keeping it wide enough to read and every divider within the view. */
    void drag(int column, double x, double viewWidth) {
        double others = left(widths.length) - widths[column];
        double most = Math.max(minimums[column], viewWidth - GRAB - others);
        widths[column] = Math.clamp(x - left(column), minimums[column], most);
    }

    void reset(int column) {
        widths[column] = defaults[column];
    }
}
