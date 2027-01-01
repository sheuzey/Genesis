package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Drawing.Level;
import com.heuzey.genesis.chart.Drawing.Line;
import com.heuzey.genesis.chart.Drawing.Point;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.JsonFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What the user drew, by stock. All charts of a stock show the same, in every window and at every launch, so each change
 * is saved at once. The real, replay and test feeds each have their own set. For the UI thread only.
 */
public final class Drawings {

    /** Purple, which no study uses. */
    public static final String FIRST_COLOR = "#bc8cff";
    /** Beside the sets in the file, because it is the same for all of them. */
    private static final String COLOR = "color";
    private static final String KEY_LEVELS = "keyLevels";
    private static final String TRADES = "trades";

    private final JsonFile file;
    private final String set;
    /** By their number, which they have for this run only. */
    private final Map<String, Map<Long, Drawing>> bySymbol = new TreeMap<>();
    private String color = FIRST_COLOR;
    private boolean keyLevels;
    private boolean trades;
    private long numbers;
    private long version;
    private String problem;

    public Drawings(Path file, String set) {
        this.file = new JsonFile(file);
        this.set = set;
        ObjectNode saved = this.file.read();
        if (isColor(saved.path(COLOR).asString(""))) {
            color = saved.path(COLOR).asString();
        }
        keyLevels = saved.path(KEY_LEVELS).asBoolean(true);
        trades = saved.path(TRADES).asBoolean(true);
        saved.path(set).forEachEntry((symbol, list) -> {
            for (JsonNode n : list) {
                Drawing d = read(n);
                if (d != null) {
                    bySymbol.computeIfAbsent(symbol, s -> new LinkedHashMap<>()).put(++numbers, d);
                }
            }
        });
    }

    /** Goes up with every change. */
    public long version() {
        return version;
    }

    /** Why the last change is not on the disk, or null. */
    public String problem() {
        return problem;
    }

    public Map<Long, Drawing> of(String symbol) {
        return Collections.unmodifiableMap(bySymbol.getOrDefault(symbol, Map.of()));
    }

    /** Of everything the user drew, on the charts and the ladder, such as #bc8cff. */
    public String color() {
        return color;
    }

    /** @param color as # and six hex digits. Anything else is ignored */
    public void color(String color) {
        if (isColor(color) && !color.equals(this.color)) {
            this.color = color;
            changed();
        }
    }

    /** Whether the charts and the ladder show the {@link KeyLevels}, too. */
    public boolean showsKeyLevels() {
        return keyLevels;
    }

    public void showKeyLevels(boolean on) {
        if (on != keyLevels) {
            keyLevels = on;
            changed();
        }
    }

    /** Whether the charts show where the user bought and sold. */
    public boolean showsTrades() {
        return trades;
    }

    public void showTrades(boolean on) {
        if (on != trades) {
            trades = on;
            changed();
        }
    }

    private static boolean isColor(String text) {
        return text.matches("#[0-9a-f]{6}");
    }

    /** The price levels only, without the lines. */
    public List<Long> levels(String symbol) {
        return of(symbol).values().stream().filter(d -> d instanceof Level).map(d -> ((Level) d).price()).toList();
    }

    public void add(String symbol, Drawing... all) {
        for (Drawing d : all) {
            bySymbol.computeIfAbsent(symbol, s -> new LinkedHashMap<>()).put(++numbers, d);
        }
        changed();
    }

    /** Does nothing if it is gone by now. */
    public void replace(String symbol, long number, Drawing d) {
        if (of(symbol).containsKey(number)) {
            bySymbol.get(symbol).put(number, d);
            changed();
        }
    }

    public void remove(String symbol, long number) {
        if (of(symbol).containsKey(number)) {
            bySymbol.get(symbol).remove(number);
            changed();
        }
    }

    private void changed() {
        version++;
        ObjectNode root = file.read();
        root.put(COLOR, color);
        root.put(KEY_LEVELS, keyLevels);
        root.put(TRADES, trades);
        ObjectNode symbols = root.putObject(set);
        bySymbol.forEach((symbol, drawings) -> {
            if (!drawings.isEmpty()) {
                ArrayNode list = symbols.putArray(symbol);
                drawings.values().forEach(d -> write(d, list.addObject()));
            }
        });
        try {
            file.write(root);
            problem = null;
        } catch (IOException e) {
            problem = "Your drawings could not be saved: " + e.getClass().getSimpleName();
        }
    }

    private static void write(Drawing d, ObjectNode to) {
        switch (d) {
            case Level(long price) -> to.put("level", Px.toDecimal(price));
            case Line(Point from, Point end) -> {
                ArrayNode points = to.putArray("line");
                for (Point p : new Point[]{from, end}) {
                    points.addObject().put("time", Instant.ofEpochSecond(p.time()).toString()).put("price", Px.toDecimal(p.price()));
                }
            }
        }
    }

    /** Null if it makes no sense. */
    private static Drawing read(JsonNode n) {
        if (n.has("level")) {
            long price = price(n.path("level"));
            return price > 0 ? new Level(price) : null;
        }
        Point from = point(n.path("line").path(0));
        Point to = point(n.path("line").path(1));
        return from == null || to == null ? null : new Line(from, to);
    }

    private static Point point(JsonNode n) {
        long price = price(n.path("price"));
        Instant time = Json.time(n, "time");
        return price > 0 && time != null ? new Point(time.getEpochSecond(), price) : null;
    }

    private static long price(JsonNode n) {
        return n.isNumber() ? Px.of(n.decimalValue()) : 0;
    }
}
