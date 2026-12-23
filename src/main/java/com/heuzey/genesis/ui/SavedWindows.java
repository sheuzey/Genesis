package com.heuzey.genesis.ui;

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
    /** How much of the top edge must be on a screen, so the window can be grabbed. */
    private static final double GRIP = 120;

    /**
     * One window.
     *
     * @param divider the ladder's part of the width, from 0 to 1
     * @param symbol  null if none was loaded
     */
    public record Saved(double x, double y, double width, double height, double divider, String symbol) {
    }

    private final Path file;
    private final String set;

    public SavedWindows(Path file, String set) {
        this.file = file;
        this.set = set;
    }

    /** The windows of the last run, back to front. Empty if there are none, or the file cannot be used. */
    public List<Saved> load() {
        List<Saved> result = new ArrayList<>();
        for (JsonNode w : all().path(set)) {
            Saved s = new Saved(number(w, "x"), number(w, "y"), number(w, "width"), number(w, "height"), number(w, "divider"),
                    w.path("symbol").asString(null));
            if (Double.isFinite(s.x + s.y + s.width + s.height + s.divider) && s.divider >= 0 && s.divider <= 1) {
                result.add(s);
            }
        }
        return result;
    }

    public void save(List<Saved> windows) {
        ObjectNode root = all();
        ArrayNode list = root.putArray(set);
        for (Saved s : windows) {
            ObjectNode w = list.addObject().put("x", s.x).put("y", s.y).put("width", s.width).put("height", s.height).put("divider", s.divider);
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
            double seen = Math.min(s.x + s.width, screen.getMaxX()) - Math.max(s.x, screen.getMinX());
            if (seen >= GRIP && s.y >= screen.getMinY() - 1 && s.y <= screen.getMaxY() - 40) {
                return new Saved(s.x, s.y, size(s.width, MIN_WIDTH, screen.getWidth()), size(s.height, MIN_HEIGHT, screen.getHeight()),
                        s.divider, s.symbol);
            }
        }
        Rectangle2D main = screens.getFirst();
        double width = size(s.width, MIN_WIDTH, main.getWidth());
        double height = size(s.height, MIN_HEIGHT, main.getHeight());
        return new Saved(main.getMinX() + (main.getWidth() - width) / 2, main.getMinY() + (main.getHeight() - height) / 2, width, height,
                s.divider, s.symbol);
    }

    private static double size(double wanted, double least, double most) {
        return Math.max(least, Math.min(wanted, most));
    }
}
