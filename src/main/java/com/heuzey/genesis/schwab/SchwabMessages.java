package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Turns Schwab's JSON into feed types. VERIFY: field numbers and names come from open-source clients. */
final class SchwabMessages {

    /** Statuses of orders that can still fill. */
    private static final Set<String> OPEN = Set.of("NEW", "ACCEPTED", "PENDING_ACTIVATION", "QUEUED", "WORKING",
            "PENDING_CANCEL", "PENDING_REPLACE", "PENDING_ACKNOWLEDGEMENT", "PENDING_RECALL", "AWAITING_UR_OUT",
            "AWAITING_PARENT_ORDER", "AWAITING_CONDITION", "AWAITING_STOP_CONDITION", "AWAITING_MANUAL_REVIEW",
            "AWAITING_RELEASE_TIME");

    private SchwabMessages() {
    }

    static DepthListener.Book book(String service, JsonNode c, Arrival at) {
        return new DepthListener.Book(service, c.path("key").asString(""), levels(c.path("2")), levels(c.path("3")), at);
    }

    private static List<DepthListener.Level> levels(JsonNode list) {
        List<DepthListener.Level> result = new ArrayList<>(list.size());
        for (JsonNode level : list) {
            BigDecimal price = level.path("0").decimalValue(BigDecimal.ZERO);
            long size = level.path("1").asLong(0);
            if (price.signum() > 0 && size > 0) {
                result.add(new DepthListener.Level(Px.of(price), size));
            }
        }
        return result;
    }

    /** Level-one messages carry only what changed, so this remembers the rest. One per subscription. */
    static final class TopMerger {
        private final Map<String, BigDecimal> fields = new HashMap<>();
        private Boolean hard;
        private Boolean shortable;

        DepthListener.Top merge(JsonNode c, Arrival at) {
            for (String field : List.of("1", "2", "3", "8", "11", "12", "47")) {
                if (c.has(field)) {
                    fields.put(field, c.path(field).decimalValue(BigDecimal.ZERO));
                }
            }
            if (c.has("48")) {
                hard = flag(c.path("48"));
            }
            if (c.has("49")) {
                shortable = flag(c.path("49"));
            }
            return new DepthListener.Top(c.path("key").asString(""), price("1"), price("2"), price("3"),
                    fields.getOrDefault("8", BigDecimal.ZERO).longValue(), at);
        }

        /**
         * VERIFY: fields 48 and 49 are read as 1 for yes, 0 for no, and anything else as unknown.
         * The restriction is an estimate from today's low, and misses one carried over from the day before.
         */
        DepthListener.Shorting shorting(String symbol) {
            DepthListener.Borrow borrow = shortable == null ? DepthListener.Borrow.UNKNOWN
                    : !shortable ? DepthListener.Borrow.NONE
                    : hard == null ? DepthListener.Borrow.UNKNOWN
                    : hard ? DepthListener.Borrow.HARD : DepthListener.Borrow.EASY;
            long close = price("12");
            long last = price("3");
            long low = price("11") > 0 ? Math.min(price("11"), last) : last;
            return new DepthListener.Shorting(symbol, borrow, fields.get("47"), close > 0 && last > 0 ? low * 10 <= close * 9 : null);
        }

        private static Boolean flag(JsonNode n) {
            if (n.isBoolean()) {
                return n.asBoolean();
            }
            int value = n.asInt(-1);
            return value == 1 ? Boolean.TRUE : value == 0 ? Boolean.FALSE : null;
        }

        private long price(String field) {
            return Math.max(0, Px.of(fields.getOrDefault(field, BigDecimal.ZERO)));
        }
    }

    static Position position(JsonNode account, String symbol) {
        for (JsonNode p : account.path("securitiesAccount").path("positions")) {
            if (p.path("instrument").path("symbol").asString("").equals(symbol)) {
                BigDecimal shares = number(p, "longQuantity").subtract(number(p, "shortQuantity"));
                return new Position(shares, number(p, "averagePrice"),
                        p.has("currentDayProfitLoss") ? number(p, "currentDayProfitLoss") : null);
            }
        }
        return Position.FLAT;
    }

    static List<Order> openOrders(JsonNode orders, String symbol) {
        List<Order> result = new ArrayList<>();
        for (JsonNode order : orders) {
            collect(order, symbol, result);
        }
        return result;
    }

    /** Brackets nest: the exits are children of the entry, sometimes two levels down. */
    private static void collect(JsonNode o, String symbol, List<Order> into) {
        JsonNode leg = o.path("orderLegCollection").path(0);
        String status = o.path("status").asString("");
        if (OPEN.contains(status) && leg.path("instrument").path("symbol").asString("").equals(symbol)) {
            String instruction = leg.path("instruction").asString("");
            String type = o.path("orderType").asString("");
            boolean stop = type.startsWith("STOP") || type.startsWith("TRAILING_STOP");
            BigDecimal remaining = o.has("remainingQuantity") ? number(o, "remainingQuantity")
                    : number(o, "quantity").subtract(number(o, "filledQuantity"));
            into.add(new Order(o.path("orderId").asString(""),
                    instruction.startsWith("BUY") ? Side.BUY : Side.SELL, instruction, shortType(type),
                    Px.of(number(o, stop ? "stopPrice" : "price")), remaining,
                    !o.path("session").asString("NORMAL").equals("NORMAL"), status.startsWith("AWAITING")));
        }
        for (JsonNode child : o.path("childOrderStrategies")) {
            collect(child, symbol, into);
        }
    }

    private static String shortType(String type) {
        return switch (type) {
            case "LIMIT" -> "LMT";
            case "STOP" -> "STP";
            case "STOP_LIMIT" -> "STP LMT";
            case "MARKET" -> "MKT";
            case "TRAILING_STOP" -> "TRAIL";
            case "TRAILING_STOP_LIMIT" -> "TRAIL LMT";
            default -> type.replace('_', ' ');
        };
    }

    private static BigDecimal number(JsonNode n, String field) {
        return n.path(field).decimalValue(BigDecimal.ZERO);
    }
}
