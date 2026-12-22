package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;

/** Turns Alpaca's stock messages into feed events. */
final class AlpacaMessages {

    private AlpacaMessages() {
    }

    /** @return null for message types the tape does not use */
    static FeedEvent parse(String type, JsonNode m, Arrival at) {
        String symbol = m.path("S").asString("");
        String exchange = m.path("x").asString("");
        return switch (type) {
            case "t" -> new FeedEvent.Trade(symbol, m.path("i").asLong(), exchange, number(m, "p"), number(m, "s"),
                    conditions(m.path("c")), Instant.parse(m.path("t").asString()), at);
            case "q" -> new FeedEvent.Quote(symbol, quoted(m, "bp"), quoted(m, "ap"));
            case "c" -> new FeedEvent.Correction(symbol, exchange, m.path("oi").asLong(), m.path("ci").asLong(),
                    number(m, "cp"), number(m, "cs"), conditions(m.path("cc")));
            case "x" -> new FeedEvent.Cancel(symbol, exchange, m.path("i").asLong());
            default -> null;
        };
    }

    private static BigDecimal number(JsonNode m, String field) {
        return m.path(field).decimalValue();
    }

    /** Alpaca sends 0 for a side with no quote. */
    private static BigDecimal quoted(JsonNode m, String field) {
        BigDecimal price = m.path(field).decimalValue(BigDecimal.ZERO);
        return price.signum() > 0 ? price : null;
    }

    private static Set<String> conditions(JsonNode list) {
        Set<String> result = new TreeSet<>();
        list.forEach(c -> result.add(c.asString("").strip()));
        result.remove("");
        return result.isEmpty() ? Set.of() : Set.copyOf(result);
    }
}
