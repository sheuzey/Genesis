package com.heuzey.genesis.measure;

import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Everything recorded in one run for one symbol. Safe to feed from several stream threads. */
final class Measurement {

    static final Map<String, String> BORROW_FIELDS = new TreeMap<>(Map.of(
            "46", "hard-to-borrow quantity", "47", "hard-to-borrow rate", "48", "hard to borrow", "49", "shortable"));

    final String symbol;
    final Instant started;
    final Map<String, FeedStats> feeds = new LinkedHashMap<>();
    final BookStats books = new BookStats();
    final Map<String, String> borrow = new TreeMap<>();
    final List<String> notes = new ArrayList<>();
    final List<String> sessionHours = new ArrayList<>();
    Duration elapsed = Duration.ZERO;

    Measurement(String symbol, Instant started) {
        this.symbol = symbol;
        this.started = started;
    }

    synchronized void expectSchwab() {
        feeds.put("NYSE_BOOK", new FeedStats("NYSE_BOOK", true));
        feeds.put("NASDAQ_BOOK", new FeedStats("NASDAQ_BOOK", true));
        feeds.put("L1", new FeedStats("LEVELONE_EQUITIES, all", true));
        feeds.put("L1 quote", new FeedStats("LEVELONE_EQUITIES, bid or ask", true));
        feeds.put("L1 last", new FeedStats("LEVELONE_EQUITIES, last trade", true));
        feeds.put("CHART_EQUITY", new FeedStats("CHART_EQUITY, after the minute ended", true));
    }

    synchronized void expectAlpaca(String feed) {
        feeds.put("t", new FeedStats("Alpaca " + feed + " trades", false));
        feeds.put("q", new FeedStats("Alpaca " + feed + " quotes", false));
    }

    synchronized void schwab(String service, JsonNode c, Arrival at) {
        if (!c.path("key").asString("").equals(symbol)) {
            return;
        }
        switch (service) {
            case "NYSE_BOOK", "NASDAQ_BOOK" -> {
                feeds.get(service).record(at, millis(c.path("1")));
                books.record(service, c);
            }
            case "LEVELONE_EQUITIES" -> {
                feeds.get("L1").record(at, null);
                if (c.has("1") || c.has("2") || c.has("4") || c.has("5")) {
                    feeds.get("L1 quote").record(at, millis(c.path("34")));
                }
                if (c.has("3") || c.has("9")) {
                    feeds.get("L1 last").record(at, millis(c.path("35")));
                }
                BORROW_FIELDS.keySet().stream().filter(c::has).forEach(f -> borrow.put(f, c.path(f).toString()));
            }
            case "CHART_EQUITY" -> {
                Instant began = millis(c.path("7"));
                feeds.get(service).record(at, began == null ? null : began.plusSeconds(60));
            }
            default -> {
            }
        }
    }

    synchronized void alpaca(String type, JsonNode m, Arrival at) {
        FeedStats stats = feeds.get(type);
        if (stats != null && m.path("S").asString("").equals(symbol)) {
            stats.record(at, instant(m.path("t").asString("")));
        }
    }

    synchronized void note(String text) {
        notes.add(text);
    }

    synchronized Map<String, Integer> counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        feeds.values().forEach(f -> counts.put(f.name, f.updates()));
        return counts;
    }

    synchronized String report(Duration elapsed) {
        this.elapsed = elapsed;
        return Report.markdown(this);
    }

    private static Instant millis(JsonNode n) {
        long value = n.asLong(0);
        return value <= 0 ? null : Instant.ofEpochMilli(value);
    }

    private static Instant instant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
