package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.net.Json;
import javafx.geometry.Rectangle2D;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Remembers the open windows between launches. The real, replay and test feeds each have their own set.
 * It never holds whether orders were live: every window starts simulated.
 */
public final class SavedWindows {

    static final double MIN_WIDTH = 660;
    static final double MIN_HEIGHT = 680;
    /** What a chart adds to the width of a window. */
    private static final double CHART = 640;
    private static final double FIRST_WIDTH = 1240;
    private static final double FIRST_HEIGHT = 880;
    /** How much of the top edge must be on a screen, so the window can be grabbed. */
    private static final double GRIP = 120;

    /**
     * One window.
     *
     * @param divider the ladder's part of the width that it shares with the tape, from 0 to 1
     * @param share   the charts' part of the whole width, or 0 without a chart
     * @param charts  null without a chart
     * @param symbol  null if none was loaded
     */
    public record Saved(double x, double y, double width, double height, double divider, double share, Dock<ChartSetup> charts, String symbol) {

        /** The narrowest that this window can be. */
        double minWidth() {
            return MIN_WIDTH + (charts != null ? ChartArea.MIN_WIDTH : 0);
        }
    }

    private final Path file;
    private final String set;

    public SavedWindows(Path file, String set) {
        this.file = file;
        this.set = set;
    }

    /**
     * The windows of the last run, back to front. Empty if there are none, or the file cannot be used.
     *
     * @param screens as in {@link #onScreen}
     */
    List<Saved> load(List<Rectangle2D> screens) {
        List<Saved> result = new ArrayList<>();
        for (JsonNode w : all().path(set)) {
            Saved s = new Saved(number(w, "x"), number(w, "y"), number(w, "width"), number(w, "height"), number(w, "divider"),
                    w.path("share").asDouble(0), charts(w.path("charts")), w.path("symbol").asString(null));
            if (Double.isFinite(s.x + s.y + s.width + s.height + s.divider + s.share) && s.divider >= 0 && s.divider <= 1
                    && s.share >= 0 && s.share < 1) {
                s = onScreen(s, screens);
                // Saved before there were charts.
                result.add(w.has("share") ? s : withChart(s, screens));
            }
        }
        return result;
    }

    public void save(List<Saved> windows) {
        ObjectNode root = all();
        ArrayNode list = root.putArray(set);
        for (Saved s : windows) {
            ObjectNode w = list.addObject().put("x", s.x).put("y", s.y).put("width", s.width).put("height", s.height).put("divider", s.divider)
                    .put("share", s.share);
            if (s.charts != null) {
                write(s.charts, w.putObject("charts"));
            }
            if (s.symbol != null) {
                w.put("symbol", s.symbol);
            }
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            // Written beside it and then moved, so a crash cannot leave half a file.
            Path fresh = file.resolveSibling(file.getFileName() + ".new");
            Files.writeString(fresh, root.toPrettyString());
            Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("Could not save the windows: " + e.getClass().getSimpleName());
        }
    }

    private ObjectNode all() {
        try {
            if (Files.exists(file) && Json.MAPPER.readTree(Files.readString(file)) instanceof ObjectNode o) {
                return o;
            }
        } catch (IOException | RuntimeException e) {
            // A damaged file only costs the layout.
        }
        return Json.MAPPER.createObjectNode();
    }

    private static void write(Dock<ChartSetup> dock, ObjectNode to) {
        switch (dock) {
            case Dock.Leaf<ChartSetup>(ChartSetup chart) -> {
                ArrayNode studies = to.put("timeframe", chart.timeframe().label()).putArray("studies");
                chart.studies().forEach(s -> studies.add(s.label()));
            }
            case Dock.Split<ChartSetup> split -> {
                ArrayNode parts = to.put("stacked", split.stacked()).putArray("parts");
                split.parts().forEach(p -> write(p.dock(), parts.addObject().put("share", p.share())));
            }
        }
    }

    /** Null if there are none. Whatever cannot be read is left out. */
    private static Dock<ChartSetup> charts(JsonNode n) {
        if (n.has("parts")) {
            List<Dock.Part<ChartSetup>> parts = new ArrayList<>();
            for (JsonNode p : n.path("parts")) {
                Dock<ChartSetup> dock = charts(p);
                if (dock != null) {
                    parts.add(new Dock.Part<>(Math.clamp(p.path("share").asDouble(1), 0.05, 1), dock));
                }
            }
            return Dock.split(n.path("stacked").asBoolean(false), parts);
        }
        if (!n.has("timeframe")) {
            return null;
        }
        List<Study> studies = new ArrayList<>();
        for (JsonNode s : n.path("studies")) {
            Study study = Study.of(s.asString(""));
            if (study != null) {
                studies.add(study);
            }
        }
        return new Dock.Leaf<>(new ChartSetup(Timeframe.of(n.path("timeframe").asString("")), List.copyOf(studies)));
    }

    /** For the very first launch: in the middle of the main screen. */
    static Saved first(List<Rectangle2D> screens) {
        Rectangle2D main = screens.getFirst();
        double width = Math.min(FIRST_WIDTH, main.getWidth());
        double height = Math.min(FIRST_HEIGHT, main.getHeight());
        double wide = Math.min(width + CHART, main.getWidth());
        return withChart(new Saved(main.getMinX() + (main.getWidth() + wide) / 2 - width, main.getMinY() + (main.getHeight() - height) / 2,
                width, height, 0.6, 0, null, null), screens);
    }

    /** Adds a chart at the left. The ladder stays where it is as long as the screen has room beside it. */
    static Saved withChart(Saved s, List<Rectangle2D> screens) {
        Rectangle2D screen = screens.stream().filter(r -> seen(s, r) >= GRIP).findFirst().orElse(screens.getFirst());
        double width = Math.max(s.width, Math.min(s.width + CHART, screen.getWidth()));
        double x = Math.max(Math.min(s.x, screen.getMinX()), s.x + s.width - width);
        return new Saved(x, s.y, width, s.height, s.divider, Math.clamp((width - s.width) / width, 0.35, 0.6),
                new Dock.Leaf<>(ChartSetup.DEFAULT), s.symbol);
    }

    private static double seen(Saved s, Rectangle2D screen) {
        return Math.min(s.x + s.width, screen.getMaxX()) - Math.max(s.x, screen.getMinX());
    }

    private static double number(JsonNode n, String field) {
        return n.path(field).asDouble(Double.NaN);
    }

    /**
     * Moves a window whose screen is gone onto the first one, and shrinks one that is too large.
     *
     * @param screens the usable area of each screen, the main one first
     */
    static Saved onScreen(Saved s, List<Rectangle2D> screens) {
        for (Rectangle2D screen : screens) {
            if (seen(s, screen) >= GRIP && s.y >= screen.getMinY() - 1 && s.y <= screen.getMaxY() - 40) {
                return place(s, s.x, s.y, size(s.width, s.minWidth(), screen.getWidth()), size(s.height, MIN_HEIGHT, screen.getHeight()));
            }
        }
        Rectangle2D main = screens.getFirst();
        double width = size(s.width, s.minWidth(), main.getWidth());
        double height = size(s.height, MIN_HEIGHT, main.getHeight());
        return place(s, main.getMinX() + (main.getWidth() - width) / 2, main.getMinY() + (main.getHeight() - height) / 2, width, height);
    }

    private static Saved place(Saved s, double x, double y, double width, double height) {
        return new Saved(x, y, width, height, s.divider, s.share, s.charts, s.symbol);
    }

    private static double size(double wanted, double least, double most) {
        return Math.max(least, Math.min(wanted, most));
    }
}
