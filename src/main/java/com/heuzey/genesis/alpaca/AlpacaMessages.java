package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

/** Turns Alpaca's stock messages into feed events. */
final class AlpacaMessages {

    private AlpacaMessages() {
    }

    /** @return null for message types the tape does not use */
    static FeedEvent parse(String type, JsonNode m, Arrival at) {
        String symbol = symbol(m);
        String exchange = m.path("x").asString("");
        return switch (type) {
            case "t" -> new FeedEvent.Trade(symbol, m.path("i").asLong(), exchange, number(m, "p"), number(m, "s"),
                    time(m), at, setsLast(m));
            case "q" -> new FeedEvent.Quote(symbol, quoted(m, "bp"), quoted(m, "ap"), m.path("bs").asLong(0), m.path("as").asLong(0), time(m), at);
            case "c" -> new FeedEvent.Correction(symbol, exchange, m.path("oi").asLong(), m.path("ci").asLong(),
                    number(m, "cp"), number(m, "cs"));
            case "x" -> new FeedEvent.Cancel(symbol, exchange, m.path("i").asLong());
            case "l" -> new FeedEvent.Limits(symbol, Px.of(number(m, "u")), Px.of(number(m, "d")), time(m));
            default -> null;
        };
    }

    /** Whose message it is, written as everywhere in Genesis. */
    static String symbol(JsonNode m) {
        return ShareClass.withSlash(m.path("S").asString(""));
    }

    /** Conditions of trades that are reported late or out of order. They can come during a halt. */
    private static final Set<String> LATE = Set.of("4", "G", "L", "P", "U", "Z");

    /** Whether the trade just happened, so that the stock does trade. */
    static boolean isNew(JsonNode trade) {
        return trade.path("c").valueStream().noneMatch(c -> LATE.contains(c.asString("")));
    }

    /**
     * Conditions of trades that leave the last price as it is: odd lots, average and other special prices, late reports and
     * the summary messages of the exchanges. Schwab's last price agreed in all 96 comparisons on 2026-12-28.
     */
    private static final Set<String> NOT_LAST = Set.of("B", "C", "H", "I", "M", "N", "Q", "R", "V", "W", "7", "9");

    static boolean setsLast(JsonNode trade) {
        return isNew(trade) && trade.path("c").valueStream().noneMatch(c -> NOT_LAST.contains(c.asString("")));
    }

    /** The reasons that mean a volatility pause, on both tapes. */
    private static final Set<String> VOLATILITY = Set.of("M", "LUDP", "LUDS", "T5", "T7");

    /**
     * The messages that are about halts. An "imbalance" is not one: Alpaca only gives a price, without any shares, and its
     * own example is from the second in which a pause began. That is when the exchanges publish the reference price of the
     * reopening auction. In all 11 messages of 8 pauses on 2026-12-28 it was one of the two limits, and it came again when a
     * pause got longer.
     *
     * @return whether anything changed
     */
    static boolean halt(HaltTracker tracker, String type, JsonNode m) {
        return switch (type) {
            case "l" -> tracker.limits(Px.of(number(m, "u")), Px.of(number(m, "d")));
            case "i" -> tracker.reference(Px.of(number(m, "p")), time(m));
            case "s" -> status(tracker, m.path("sc").asString(""), m.path("rc").asString("").strip(), m.path("rm").asString("").strip(), time(m));
            default -> false;
        };
    }

    /** The codes are those of the two tapes: numbers for NYSE and the smaller exchanges, letters for Nasdaq. The others are not about halts. */
    private static boolean status(HaltTracker tracker, String code, String reason, String text, Instant at) {
        boolean volatility = code.equals("P") || VOLATILITY.contains(reason);
        return switch (code) {
            case "2", "H", "P" -> tracker.halted(volatility ? "Volatility pause" : reason(reason, text), volatility, at);
            case "Q" -> tracker.quoting(reason(reason, text), at);
            case "3", "T" -> tracker.trading(at);
            default -> false;
        };
    }

    private static String reason(String code, String text) {
        return switch (code) {
            case "T1", "P" -> "News pending";
            case "T2", "D" -> "News released";
            case "T3" -> "News released, reopening is set";
            case "T6" -> "Unusual market activity";
            case "T12", "A" -> "The exchange asked the company for information";
            case "H10" -> "Suspended by the SEC";
            case "I" -> "Order imbalance";
            case "IPO1", "IPOQ", "IPOE" -> "New listing, not trading yet";
            case "MWC1", "1" -> "Market-wide halt, level 1";
            case "MWC2", "2" -> "Market-wide halt, level 2";
            case "MWC3", "3" -> "Market-wide halt, level 3";
            default -> text;
        };
    }

    private static Instant time(JsonNode m) {
        return Instant.parse(m.path("t").asString());
    }

    private static BigDecimal number(JsonNode m, String field) {
        return m.path(field).decimalValue();
    }

    /** Alpaca sends 0 for a side with no quote. */
    private static BigDecimal quoted(JsonNode m, String field) {
        BigDecimal price = m.path(field).decimalValue(BigDecimal.ZERO);
        return price.signum() > 0 ? price : null;
    }
}
