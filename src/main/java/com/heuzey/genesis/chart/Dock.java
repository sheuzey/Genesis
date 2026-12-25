package com.heuzey.genesis.chart;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * How several views share a space. One view fills it, or it is split into parts side by side or on top of each other,
 * and each part can be split again. It never changes: every change gives a new one.
 */
public sealed interface Dock<T> {

    enum Side {
        LEFT, RIGHT, TOP, BOTTOM;

        boolean stacked() {
            return this == TOP || this == BOTTOM;
        }

        boolean first() {
            return this == LEFT || this == TOP;
        }
    }

    record Leaf<T>(T item) implements Dock<T> {
    }

    /** @param share the part of the space it gets. Together they make 1 */
    record Part<T>(double share, Dock<T> dock) {
    }

    /** @param stacked true if the parts are on top of each other */
    record Split<T>(boolean stacked, List<Part<T>> parts) implements Dock<T> {
    }

    default List<T> items() {
        return switch (this) {
            case Leaf<T> leaf -> List.of(leaf.item);
            case Split<T> split -> split.parts.stream().flatMap(p -> p.dock.items().stream()).toList();
        };
    }

    default <R> Dock<R> map(Function<T, R> change) {
        return replace(item -> new Leaf<>(change.apply(item)));
    }

    /** Null if nothing is left. The others keep their proportions. */
    default Dock<T> without(T gone) {
        return replace(item -> item.equals(gone) ? null : new Leaf<>(item));
    }

    /** Gives a new view half of the place of another one. */
    default Dock<T> with(T added, T beside, Side side) {
        return replace(item -> item.equals(beside) ? pair(added, new Leaf<>(item), side, 0.5) : new Leaf<>(item));
    }

    /** Puts a new view along a whole edge. */
    default Dock<T> with(T added, Side side) {
        return pair(added, this, side, 1.0 / 3);
    }

    default Dock<T> swap(T a, T b) {
        return map(item -> item.equals(a) ? b : item.equals(b) ? a : item);
    }

    private static <T> Dock<T> pair(T added, Dock<T> other, Side side, double share) {
        Part<T> one = new Part<>(share, new Leaf<>(added));
        Part<T> two = new Part<>(1 - share, other);
        return split(side.stacked(), side.first() ? List.of(one, two) : List.of(two, one));
    }

    /** @param change gives what takes the place of a view, or null for nothing */
    private <R> Dock<R> replace(Function<T, Dock<R>> change) {
        return switch (this) {
            case Leaf<T> leaf -> change.apply(leaf.item);
            case Split<T> split -> {
                List<Part<R>> parts = new ArrayList<>();
                for (Part<T> p : split.parts) {
                    Dock<R> dock = p.dock.replace(change);
                    if (dock != null) {
                        parts.add(new Part<>(p.share, dock));
                    }
                }
                yield split(split.stacked, parts);
            }
        };
    }

    /** Never leaves a split inside another one that goes the same way, or one with a single part. */
    static <T> Dock<T> split(boolean stacked, List<Part<T>> parts) {
        List<Part<T>> flat = new ArrayList<>();
        for (Part<T> p : parts) {
            if (p.dock instanceof Split<T> inner && inner.stacked == stacked) {
                inner.parts.forEach(i -> flat.add(new Part<>(p.share * i.share, i.dock)));
            } else {
                flat.add(p);
            }
        }
        if (flat.size() < 2) {
            return flat.isEmpty() ? null : flat.getFirst().dock;
        }
        double all = flat.stream().mapToDouble(Part::share).sum();
        return new Split<>(stacked, flat.stream().map(p -> new Part<>(p.share / all, p.dock)).toList());
    }
}
