package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.Group;
import javafx.geometry.Rectangle2D;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What is remembered of the blotter window. Not the account that it showed: it always starts with the real one.
 *
 * @param divider the part of the height for the orders, from 0 to 1
 * @param orders  each column's part of the width, or empty for the usual ones
 * @param results the same for the table with the profit
 * @param closed  the groups of which only the heading shows
 * @param open    whether it is open
 */
record SavedBlotter(double x, double y, double width, double height, double divider, List<Double> orders, List<Double> results, Set<Group> closed,
                    boolean open) {

    static final double MIN_WIDTH = 800;
    static final double MIN_HEIGHT = 420;

    /** For the first time: in front of this window. */
    static SavedBlotter first(double x, double y) {
        return new SavedBlotter(x + 60, y + 60, 980, 700, 0.6, List.of(), List.of(), Set.of(Group.UNFILLED), false);
    }

    /** Null if there is nothing usable. */
    static SavedBlotter read(JsonNode n) {
        double x = n.path("x").asDouble(Double.NaN);
        double y = n.path("y").asDouble(Double.NaN);
        double width = n.path("width").asDouble(Double.NaN);
        double height = n.path("height").asDouble(Double.NaN);
        if (!Double.isFinite(x + y + width + height)) {
            return null;
        }
        return new SavedBlotter(x, y, width, height, Math.clamp(n.path("divider").asDouble(0.6), 0.1, 0.9), numbers(n.path("orders")), numbers(n.path("results")),
                Arrays.stream(Group.values()).filter(g -> n.path("closed").valueStream().anyMatch(v -> v.asString("").equals(g.name())))
                        .collect(Collectors.toUnmodifiableSet()), n.path("open").asBoolean(false));
    }

    private static List<Double> numbers(JsonNode list) {
        return list.valueStream().map(n -> n.asDouble(0)).toList();
    }

    void write(ObjectNode to) {
        to.put("x", x).put("y", y).put("width", width).put("height", height).put("divider", divider).put("open", open);
        orders.forEach(to.putArray("orders")::add);
        results.forEach(to.putArray("results")::add);
        ArrayNode names = to.putArray("closed");
        closed.stream().sorted().forEach(g -> names.add(g.name()));
    }

    SavedBlotter with(boolean nowOpen) {
        return new SavedBlotter(x, y, width, height, divider, orders, results, closed, nowOpen);
    }

    /** @param screens as in {@link SavedWindows#onScreen} */
    SavedBlotter onScreen(List<Rectangle2D> screens) {
        Rectangle2D r = SavedWindows.onScreen(x, y, width, height, MIN_WIDTH, MIN_HEIGHT, screens);
        return new SavedBlotter(r.getMinX(), r.getMinY(), r.getWidth(), r.getHeight(), divider, orders, results, closed, open);
    }
}
