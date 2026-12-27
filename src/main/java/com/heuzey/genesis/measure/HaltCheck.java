package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Whether this Alpaca account gets the messages about halts, and what is in them. Alpaca does not say which plans have
 * them, nor what the price in an "imbalance" is. So this puts it beside the stock's price limits.
 */
final class HaltCheck {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US).withZone(FeedInfo.MARKET);

    private final Access to;
    private final Map<String, JsonNode> limits = new HashMap<>();
    private final StringBuilder raw = new StringBuilder();
    private int limitMessages;
    private int statuses;
    private int prices;
    private int atLimit;

    HaltCheck(Access to) {
        this.to = to;
    }

    /** Listens to all stocks. */
    String listen(String feed, Duration length) throws Exception {
        Path capture = to.capture("HALTS-", feed.toUpperCase(Locale.ROOT), Instant.now());
        int accepted = 0;
        try (AlpacaStream stream = AlpacaStream.connect(to.http(), to.alpaca(), feed, to.secrets(), new AlpacaStream.Listener() {
            @Override
            public void onData(String type, JsonNode message, Arrival at) {
                HaltCheck.this.onData(type, message);
            }

            @Override
            public void onLost(String reason) {
                System.out.println("Connection lost: " + reason);
            }
        })) {
            for (String channel : List.of(AlpacaStream.STATUSES, AlpacaStream.IMBALANCES, AlpacaStream.LIMITS)) {
                accepted += asks(stream, channel) ? 1 : 0;
            }
            if (accepted > 0) {
                System.out.println("Listening to all stocks for " + (length.toMinutes() > 0 ? length.toMinutes() + " minutes" : length.toSeconds() + " seconds") + ".\n");
                Thread.sleep(length);
            }
        }
        String report = report(accepted);
        System.out.println("\n" + report);
        synchronized (this) {
            Files.writeString(capture, raw);
        }
        System.out.println("Raw messages: " + capture);
        return report;
    }

    /** For all stocks, or if that is refused for one. */
    private static boolean asks(AlpacaStream stream, String channel) {
        for (String symbol : List.of("*", "SPY")) {
            try {
                stream.subscribe(channel, symbol);
                System.out.println("OK       " + channel + (symbol.equals("*") ? " of all stocks" : " of single stocks only"));
                return true;
            } catch (Exception e) {
                System.out.println("REFUSED  " + channel + " for " + symbol + ": " + (e instanceof IOException ? e.getMessage() : e.getClass().getSimpleName()));
            }
        }
        return false;
    }

    private synchronized void onData(String type, JsonNode m) {
        String symbol = m.path("S").asString("");
        switch (type) {
            case "l" -> {
                limitMessages++;
                if (price(m, "u").signum() > 0) {
                    limits.put(symbol, m);
                }
            }
            case "s" -> {
                statuses++;
                show(m, symbol + "  " + m.path("sc").asString("") + " " + m.path("sm").asString("") + "  " + m.path("rc").asString("") + " " + m.path("rm").asString(""));
            }
            case "i" -> {
                prices++;
                JsonNode known = limits.get(symbol);
                String place = known == null ? "its limits are not known" : price(m, "p").compareTo(price(known, "u")) == 0 ? "its upper limit"
                        : price(m, "p").compareTo(price(known, "d")) == 0 ? "its lower limit"
                        : "not a limit: those are " + price(known, "d") + " and " + price(known, "u");
                atLimit += place.startsWith("its upper") || place.startsWith("its lower") ? 1 : 0;
                show(m, symbol + "  imbalance price " + price(m, "p") + " = " + place);
            }
            default -> {
            }
        }
    }

    private void show(JsonNode m, String text) {
        raw.append(m).append('\n');
        System.out.println(TIME.format(Instant.parse(m.path("t").asString())) + "  " + text);
    }

    private static BigDecimal price(JsonNode m, String field) {
        return m.path(field).decimalValue(BigDecimal.ZERO);
    }

    private synchronized String report(int accepted) {
        if (accepted == 0) {
            return "This account gets nothing about halts from Alpaca.";
        }
        return "Trading statuses: " + statuses + ". Price limits: " + limitMessages + " messages for " + limits.size() + " stocks. Imbalance prices: " + prices
                + (prices == 0 ? "." : ", " + atLimit + " of them equal to a price limit.")
                + (statuses + limitMessages + prices == 0 ? "\nNothing came. On a trading day between 9:30 and 16:00 ET that means this account does not get them." : "");
    }
}
