package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.NewsSetup;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.net.JsonFile;
import javafx.geometry.Rectangle2D;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Remembers the open windows between launches. The real, replay and test feeds each have their own set.
 * It never holds whether orders were live or Auto Send was on: every window starts simulated, and asks before it sends.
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
     * What the user set in a window, apart from its place and its charts.
     *
     * @param expanded    which chart (or the news) fills the window, counted as in {@link Dock#items}, or -1
     * @param step        how many price steps one ladder row covers
     * @param quantity    shares per order
     * @param offset      how many cents beyond the quote the order buttons go
     * @param volume      whether the ladder has a column with the volume at each price
     * @param minimumSize the smallest trade on the tape
     * @param columns     each tape column's part of the width, or empty for the usual ones
     */
    public record Settings(int expanded, int step, long quantity, long offset, boolean volume, long minimumSize, List<Double> columns) {

        public static final Settings DEFAULT = new Settings(-1, 1, 100, 0, false, 0, List.of());

        /** For another window that opens beside this one, with another symbol. */
        Settings another() {
            return new Settings(-1, 1, DEFAULT.quantity, DEFAULT.offset, volume, minimumSize, columns);
        }
    }

    /**
     * One window.
     *
     * @param divider the ladder's part of the width that it shares with the tape, from 0 to 1
     * @param share   the part of the whole width for the charts and the news, or 0 without any
     * @param charts  those and how they are docked, or null without any
     * @param symbol  null if none was loaded
     */
    public record Saved(double x, double y, double width, double height, double divider, double share, Dock<PaneSetup> charts, String symbol,
                        Settings settings) {

        Saved(double x, double y, double width, double height, double divider, double share, Dock<PaneSetup> charts, String symbol) {
            this(x, y, width, height, divider, share, charts, symbol, Settings.DEFAULT);
        }

        /** The narrowest that this window can be. */
        double minWidth() {
            return MIN_WIDTH + (charts != null ? ChartArea.MIN_WIDTH : 0);
        }
    }

    private static final String BLOTTER = "-blotter";
    private static final String SCANNER = "-scanner";

    private final JsonFile file;
    private final String set;

    public SavedWindows(Path file, String set) {
        this.file = new JsonFile(file);
        this.set = set;
    }

    /**
     * The windows of the last run, back to front. Empty if there are none, or the file cannot be used.
     *
     * @param screens as in {@link #onScreen}
     */
    List<Saved> load(List<Rectangle2D> screens) {
        List<Saved> result = new ArrayList<>();
        for (JsonNode w : file.read().path(set)) {
            Saved s = new Saved(number(w, "x"), number(w, "y"), number(w, "width"), number(w, "height"), number(w, "divider"),
                    w.path("share").asDouble(0), charts(w.path("charts")), w.path("symbol").asString(null), settings(w));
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
        ObjectNode root = file.read();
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
            Settings t = s.settings;
            ArrayNode columns = w.put("expanded", t.expanded).put("step", t.step).put("quantity", t.quantity).put("offset", t.offset).put("volume", t.volume)
                    .put("minimumSize", t.minimumSize).putArray("columns");
            t.columns.forEach(columns::add);
        }
        write(root);
    }

    /** Null if it was never open, or cannot be read. */
    SavedBlotter blotter() {
        return SavedBlotter.read(file.read().path(set + BLOTTER));
    }

    void save(SavedBlotter blotter) {
        ObjectNode root = file.read();
        blotter.write(root.putObject(set + BLOTTER));
        write(root);
    }

    /** Null if it was never open, or cannot be read. */
    SavedScanner scanner() {
        return SavedScanner.read(file.read().path(set + SCANNER));
    }

    void save(SavedScanner scanner) {
        ObjectNode root = file.read();
        scanner.write(root.putObject(set + SCANNER));
        write(root);
    }

    private void write(ObjectNode root) {
        try {
            file.write(root);
        } catch (IOException e) {
            System.err.println("Could not save the windows: " + e.getClass().getSimpleName());
        }
    }

    /** Whatever is missing or makes no sense gets its usual value. The views check the step and the columns themselves. */
    private static Settings settings(JsonNode w) {
        Settings usual = Settings.DEFAULT;
        List<Double> columns = new ArrayList<>();
        w.path("columns").forEach(c -> columns.add(c.asDouble(0)));
        return new Settings(w.path("expanded").asInt(usual.expanded), w.path("step").asInt(usual.step),
                Math.clamp(w.path("quantity").asLong(usual.quantity), 0, OrderBar.MOST_SHARES),
                Math.clamp(w.path("offset").asLong(usual.offset), 0, OrderBar.MOST_CENTS), w.path("volume").asBoolean(usual.volume),
                Math.clamp(w.path("minimumSize").asLong(usual.minimumSize), 0, TapePane.MOST_MINIMUM), List.copyOf(columns));
    }

    private static void write(Dock<PaneSetup> dock, ObjectNode to) {
        switch (dock) {
            case Dock.Leaf<PaneSetup>(NewsSetup news) -> {
                // What is hidden, so that a kind that comes with a later version shows up.
                ArrayNode hidden = to.put("news", true).putArray("hidden");
                Kind.ALL.stream().filter(k -> !news.kinds().contains(k)).sorted().forEach(k -> hidden.add(k.name()));
            }
            case Dock.Leaf<PaneSetup>(ChartSetup chart) -> {
                ArrayNode studies = to.put("timeframe", chart.timeframe().label()).put("vwapWidth", chart.vwapWidth())
                        .put("volume", chart.volume()).put("macd", chart.macd()).putArray("studies");
                chart.studies().stream().filter(s -> !s.equals(Study.PIVOTS)).forEach(s -> studies.add(s.label()));
                // By itself, so that a chart from before there were any has them too.
                to.put("pivots", chart.studies().contains(Study.PIVOTS));
                ObjectNode spans = to.putObject("spans");
                chart.spans().forEach((t, span) -> spans.put(t.label(), span.label()));
            }
            case Dock.Split<PaneSetup> split -> {
                ArrayNode parts = to.put("stacked", split.stacked()).putArray("parts");
                split.parts().forEach(p -> write(p.dock(), parts.addObject().put("share", p.share())));
            }
        }
    }

    /** Null if there are none. Whatever cannot be read is left out. */
    private static Dock<PaneSetup> charts(JsonNode n) {
        if (n.has("parts")) {
            List<Dock.Part<PaneSetup>> parts = new ArrayList<>();
            for (JsonNode p : n.path("parts")) {
                Dock<PaneSetup> dock = charts(p);
                if (dock != null) {
                    parts.add(new Dock.Part<>(Math.clamp(p.path("share").asDouble(1), 0.05, 1), dock));
                }
            }
            return Dock.split(n.path("stacked").asBoolean(false), parts);
        }
        if (n.path("news").asBoolean(false)) {
            if (!n.has("hidden")) {
                return new Dock.Leaf<>(NewsSetup.DEFAULT);
            }
            return new Dock.Leaf<>(new NewsSetup(Kind.ALL.stream().filter(k -> n.path("hidden").valueStream().noneMatch(v -> v.asString("").equals(k.name())))
                    .collect(Collectors.toUnmodifiableSet())));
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
        if (n.path("pivots").asBoolean(true) && !studies.contains(Study.PIVOTS)) {
            studies.add(Study.PIVOTS);
        }
        Map<Timeframe, Span> spans = new EnumMap<>(Timeframe.class);
        for (Timeframe t : Timeframe.values()) {
            String picked = n.path("spans").path(t.label()).asString("");
            Span.choices(t).stream().filter(s -> s.label().equals(picked)).forEach(s -> spans.put(t, s));
        }
        return new Dock.Leaf<>(new ChartSetup(Timeframe.of(n.path("timeframe").asString("")), Map.copyOf(spans), List.copyOf(studies),
                Math.clamp(n.path("vwapWidth").asInt(ChartSetup.VWAP_WIDTH), 1, ChartSetup.MOST_WIDTH), height(n, "volume", ChartSetup.VOLUME), height(n, "macd", ChartSetup.MACD)));
    }

    private static double height(JsonNode chart, String of, double usual) {
        return Math.clamp(chart.path(of).asDouble(usual), 0.05, 0.9);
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
        Rectangle2D screen = screens.stream().filter(r -> seen(s.x, s.width, r) >= GRIP).findFirst().orElse(screens.getFirst());
        double width = Math.max(s.width, Math.min(s.width + CHART, screen.getWidth()));
        double x = Math.max(Math.min(s.x, screen.getMinX()), s.x + s.width - width);
        return new Saved(x, s.y, width, s.height, s.divider, Math.clamp((width - s.width) / width, 0.35, 0.6),
                new Dock.Leaf<>(ChartSetup.DEFAULT), s.symbol, s.settings);
    }

    private static double seen(double x, double width, Rectangle2D screen) {
        return Math.min(x + width, screen.getMaxX()) - Math.max(x, screen.getMinX());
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
        Rectangle2D r = onScreen(s.x, s.y, s.width, s.height, s.minWidth(), MIN_HEIGHT, screens);
        return new Saved(r.getMinX(), r.getMinY(), r.getWidth(), r.getHeight(), s.divider, s.share, s.charts, s.symbol, s.settings);
    }

    /** The same for any window, with the smallest size that it can have. */
    static Rectangle2D onScreen(double x, double y, double width, double height, double minWidth, double minHeight, List<Rectangle2D> screens) {
        for (Rectangle2D screen : screens) {
            if (seen(x, width, screen) >= GRIP && y >= screen.getMinY() - 1 && y <= screen.getMaxY() - 40) {
                return new Rectangle2D(x, y, size(width, minWidth, screen.getWidth()), size(height, minHeight, screen.getHeight()));
            }
        }
        Rectangle2D main = screens.getFirst();
        double w = size(width, minWidth, main.getWidth());
        double h = size(height, minHeight, main.getHeight());
        return new Rectangle2D(main.getMinX() + (main.getWidth() - w) / 2, main.getMinY() + (main.getHeight() - h) / 2, w, h);
    }

    private static double size(double wanted, double least, double most) {
        return Math.max(least, Math.min(wanted, most));
    }
}
