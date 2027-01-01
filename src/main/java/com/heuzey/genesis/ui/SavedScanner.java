package com.heuzey.genesis.ui;

import com.heuzey.genesis.scanner.ScanFilter;
import javafx.geometry.Rectangle2D;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * What is remembered of the scanner's window.
 *
 * @param dividers where the movers and the halted stocks begin, as parts of the height from 0 to 1
 * @param runners  each column's part of the width, or empty for the usual ones
 * @param movers   the same for the movers
 * @param halts    the same for the halted stocks
 * @param sound    whether a stock that starts to run makes a sound
 * @param alarm    whether a stock that gets close to a halt makes one, also while this window is closed
 * @param open     whether it is open
 */
record SavedScanner(double x, double y, double width, double height, List<Double> dividers, List<Double> runners, List<Double> movers, List<Double> halts,
                    ScanFilter filter, boolean sound, boolean alarm, boolean open) {

    static final double MIN_WIDTH = 760;
    static final double MIN_HEIGHT = 480;
    private static final List<Double> DIVIDERS = List.of(0.35, 0.72);

    /** For the first time: in front of this window. */
    static SavedScanner first(double x, double y) {
        return new SavedScanner(x + 40, y + 90, 1_060, 780, DIVIDERS, List.of(), List.of(), List.of(), ScanFilter.USUAL, true, true, false);
    }

    /** Null if there is nothing usable. */
    static SavedScanner read(JsonNode n) {
        double x = n.path("x").asDouble(Double.NaN);
        double y = n.path("y").asDouble(Double.NaN);
        double width = n.path("width").asDouble(Double.NaN);
        double height = n.path("height").asDouble(Double.NaN);
        if (!Double.isFinite(x + y + width + height)) {
            return null;
        }
        JsonNode f = n.path("filter");
        ScanFilter usual = ScanFilter.USUAL;
        ScanFilter filter = new ScanFilter(Math.max(0, f.path("lowest").asLong(usual.lowest())), Math.max(0, f.path("highest").asLong(usual.highest())),
                Math.max(0, f.path("change").asDouble(usual.change())), Math.max(0, f.path("relative").asDouble(usual.relative())),
                Math.max(0, f.path("shares").asLong(usual.shares())), f.path("withNews").asBoolean(usual.withNews()),
                Math.max(0, f.path("rise").asDouble(usual.rise())), Math.clamp(f.path("minutes").asInt(usual.minutes()), 1, ScanFilter.MOST_MINUTES));
        List<Double> dividers = numbers(n.path("dividers"));
        return new SavedScanner(x, y, width, height, dividers.size() == DIVIDERS.size() ? dividers : DIVIDERS, numbers(n.path("runners")), numbers(n.path("movers")),
                numbers(n.path("halts")), filter, n.path("sound").asBoolean(true), n.path("alarm").asBoolean(true), n.path("open").asBoolean(false));
    }

    private static List<Double> numbers(JsonNode list) {
        return list.valueStream().map(n -> n.asDouble(0)).toList();
    }

    void write(ObjectNode to) {
        to.put("x", x).put("y", y).put("width", width).put("height", height).put("sound", sound).put("alarm", alarm).put("open", open);
        dividers.forEach(to.putArray("dividers")::add);
        runners.forEach(to.putArray("runners")::add);
        movers.forEach(to.putArray("movers")::add);
        halts.forEach(to.putArray("halts")::add);
        to.putObject("filter").put("lowest", filter.lowest()).put("highest", filter.highest()).put("change", filter.change()).put("relative", filter.relative())
                .put("shares", filter.shares()).put("withNews", filter.withNews()).put("rise", filter.rise()).put("minutes", filter.minutes());
    }

    /** @param screens as in {@link SavedWindows#onScreen} */
    SavedScanner onScreen(List<Rectangle2D> screens) {
        Rectangle2D r = SavedWindows.onScreen(x, y, width, height, MIN_WIDTH, MIN_HEIGHT, screens);
        return new SavedScanner(r.getMinX(), r.getMinY(), r.getWidth(), r.getHeight(), dividers, runners, movers, halts, filter, sound, alarm, open);
    }
}
