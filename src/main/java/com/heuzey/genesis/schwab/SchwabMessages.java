package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed.Activity;
import com.heuzey.genesis.feed.AccountFeed.Fill;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.BookedTrades;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.OrderRequest;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Turns Schwab's JSON into feed types. VERIFY: field numbers and names come from open-source clients. */
final class SchwabMessages {

    /** Statuses of orders that can still fill. */
    private static final Set<String> OPEN = Set.of("NEW", "ACCEPTED", "PENDING_ACTIVATION", "QUEUED", "WORKING",
            "PENDING_CANCEL", "PENDING_REPLACE", "PENDING_ACKNOWLEDGEMENT", "PENDING_RECALL", "AWAITING_UR_OUT",
            "AWAITING_PARENT_ORDER", "AWAITING_CONDITION", "AWAITING_STOP_CONDITION", "AWAITING_MANUAL_REVIEW",
            "AWAITING_RELEASE_TIME");

    private static final DateTimeFormatter SCHWAB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[.SSS]Z");

    private SchwabMessages() {
    }

    /** VERIFY: field 1 is when the snapshot was taken, on the same clock as the quotes. */
    static DepthListener.Book book(String service, JsonNode c, Arrival at) {
        long millis = c.path("1").asLong(0);
        return new DepthListener.Book(service, c.path("key").asString(""), levels(c.path("2")), levels(c.path("3")),
                millis > 0 ? Instant.ofEpochMilli(millis) : null, at);
    }

    private static List<DepthListener.Level> levels(JsonNode list) {
        List<DepthListener.Level> result = new ArrayList<>(list.size());
        for (JsonNode level : list) {
            BigDecimal price = level.path("0").decimalValue(BigDecimal.ZERO);
            long size = level.path("1").asLong(0);
            if (price.signum() > 0 && size > 0) {
                result.add(new DepthListener.Level(Px.of(price), size, venues(level.path("3"))));
            }
        }
        return result;
    }

    /** VERIFY: the names are the same in both books, for an exchange that is in both. */
    private static List<DepthListener.Venue> venues(JsonNode list) {
        List<DepthListener.Venue> result = new ArrayList<>(list.size());
        for (JsonNode venue : list) {
            String name = venue.path("0").asString("");
            if (!name.isEmpty()) {
                result.add(new DepthListener.Venue(name, venue.path("1").asLong(0)));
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
            for (String field : List.of("1", "2", "3", "8", "11", "12", "34", "35", "47")) {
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
                    fields.getOrDefault("8", BigDecimal.ZERO).longValue(), time("34"), time("35"), at);
        }

        /** The exchange's time of the quote or the last trade. Checked against Alpaca on 2026-12-28. */
        private Instant time(String field) {
            long millis = fields.getOrDefault(field, BigDecimal.ZERO).longValue();
            return millis > 0 ? Instant.ofEpochMilli(millis) : null;
        }

        /**
         * Fields 48 and 49 are read as 1 for yes, 0 for no, and anything else as unknown. VERIFY: a stock with 0 in field 49.
         *
         * @param carried whether a short sale restriction from the trading day before still holds, or null while unknown
         */
        DepthListener.Shorting shorting(String symbol, Boolean carried) {
            DepthListener.Borrow borrow = shortable == null ? DepthListener.Borrow.UNKNOWN
                    : !shortable ? DepthListener.Borrow.NONE
                    : hard == null ? DepthListener.Borrow.UNKNOWN
                    : hard ? DepthListener.Borrow.HARD : DepthListener.Borrow.EASY;
            Boolean today = startedToday();
            Boolean restricted = Boolean.TRUE.equals(carried) || Boolean.TRUE.equals(today) ? Boolean.TRUE
                    : carried == null || today == null ? null : Boolean.FALSE;
            return new DepthListener.Shorting(symbol, borrow, fields.get("47"), restricted);
        }

        /**
         * Only regular hours can start a restriction. VERIFY: field 11, the day's low, leaves out the other sessions and
         * is 0 before the open. If Schwab does not send it, the last price has to do.
         */
        private Boolean startedToday() {
            long close = price("12");
            long low = price(fields.containsKey("11") ? "11" : "3");
            return close <= 0 || low <= 0 && !fields.containsKey("11") ? null : low > 0 && startsRestriction(low, close);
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

    /** Null if the message does not say. VERIFY: field 32 is read as "Normal", "Halted" or "Closed". */
    static Boolean halted(JsonNode c) {
        return c.has("32") ? "Halted".equalsIgnoreCase(c.path("32").asString("")) : null;
    }

    /** A stock that falls 10% or more below the previous close may only be shorted above the bid, that day and the next. */
    private static boolean startsRestriction(long low, long previousClose) {
        return low * 10 <= previousClose * 9;
    }

    /**
     * Whether a short sale restriction began on the last trading day before this date, so that it still holds.
     * Null if the daily prices do not say.
     */
    static Boolean carriedOver(JsonNode dailyPrices, LocalDate today) {
        TreeMap<LocalDate, JsonNode> days = new TreeMap<>();
        for (JsonNode day : dailyPrices.path("candles")) {
            days.put(Instant.ofEpochMilli(day.path("datetime").asLong()).atZone(FeedInfo.MARKET).toLocalDate(), day);
        }
        Map.Entry<LocalDate, JsonNode> last = days.lowerEntry(today);
        Map.Entry<LocalDate, JsonNode> before = last == null ? null : days.lowerEntry(last.getKey());
        if (before == null) {
            return null;
        }
        long low = Px.of(number(last.getValue(), "low"));
        long close = Px.of(number(before.getValue(), "close"));
        return low <= 0 || close <= 0 ? null : startsRestriction(low, close);
    }

    static List<Bar> candles(JsonNode prices) {
        List<Bar> result = new ArrayList<>();
        for (JsonNode c : prices.path("candles")) {
            Bar bar = candle(c.path("datetime"), c, List.of("open", "high", "low", "close", "volume"));
            if (bar != null) {
                result.add(bar);
            }
        }
        return result;
    }

    /**
     * A finished minute from the stream, or null if it makes no sense. VERIFY: schwab-py has a sequence number in field 1
     * and the prices in 2 to 5, while Schwab's own table is said to start the prices at 1. Only one of the two fits,
     * because the high must be the highest and the low the lowest.
     */
    static Bar minute(JsonNode c) {
        Bar bar = candle(c.path("7"), c, List.of("2", "3", "4", "5", "6"));
        return bar != null ? bar : candle(c.path("7"), c, List.of("1", "2", "3", "4", "5"));
    }

    /** @param fields open, high, low, close and volume */
    private static Bar candle(JsonNode millis, JsonNode c, List<String> fields) {
        long[] price = new long[4];
        for (int i = 0; i < 4; i++) {
            price[i] = Px.of(number(c, fields.get(i)));
        }
        long high = price[1];
        long low = price[2];
        return millis.asLong(0) <= 0 || low <= 0 || low > Math.min(price[0], price[3]) || high < Math.max(price[0], price[3]) ? null
                : Bar.of(millis.asLong() / 1000, price[0], high, low, price[3], number(c, fields.get(4)).longValue());
    }

    static Position position(JsonNode account, String symbol) {
        for (JsonNode p : account.path("securitiesAccount").path("positions")) {
            if (p.path("instrument").path("symbol").asString("").equals(symbol)) {
                BigDecimal shares = number(p, "longQuantity").subtract(number(p, "shortQuantity"));
                return new Position(shares, number(p, "averagePrice"));
            }
        }
        return Position.FLAT;
    }

    private static BigDecimal dayGain(JsonNode position) {
        return position.has("currentDayProfitLoss") ? number(position, "currentDayProfitLoss") : null;
    }

    /**
     * The stock positions. VERIFY: whether one that was closed today is still there, and what {@code currentDayProfitLoss}
     * counts when a part of it was closed.
     */
    static Map<String, AccountDay.Holding> holdings(JsonNode account) {
        Map<String, AccountDay.Holding> result = new HashMap<>();
        for (JsonNode p : account.path("securitiesAccount").path("positions")) {
            BigDecimal shares = number(p, "longQuantity").subtract(number(p, "shortQuantity"));
            if (isStock(p)) {
                // The value of a short position can be negative.
                BigDecimal value = number(p, "marketValue").abs();
                BigDecimal price = value.signum() == 0 || shares.signum() == 0 ? null : value.divide(shares.abs(), 4, RoundingMode.HALF_UP);
                result.put(symbol(p), new AccountDay.Holding(shares, price, dayGain(p)));
            }
        }
        return result;
    }

    static List<Order> openOrders(JsonNode orders, String symbol) {
        List<Order> result = new ArrayList<>();
        each(orders, false, (o, linked) -> {
            JsonNode leg = o.path("orderLegCollection").path(0);
            String status = o.path("status").asString("");
            if (OPEN.contains(status) && symbol(leg).equals(symbol)) {
                String instruction = leg.path("instruction").asString("");
                BigDecimal remaining = o.has("remainingQuantity") ? number(o, "remainingQuantity")
                        : number(o, "quantity").subtract(number(o, "filledQuantity"));
                result.add(new Order(o.path("orderId").asString(""), instruction.startsWith("BUY") ? Side.BUY : Side.SELL, instruction,
                        type(o, linked), price(o), remaining, isExtended(o), status.startsWith("AWAITING")));
            }
        });
        return result;
    }

    /**
     * Every order for a stock, whatever became of it. VERIFY: {@code closeTime}, and {@code time} in the execution legs.
     *
     * @param refused as from {@link #refused}
     */
    static List<AccountDay.Entry> entries(JsonNode orders, Map<String, String> refused) {
        List<AccountDay.Entry> result = new ArrayList<>();
        each(orders, false, (o, linked) -> {
            JsonNode leg = o.path("orderLegCollection").path(0);
            if (!isStock(leg) || symbol(leg).isEmpty()) {
                return;
            }
            String id = o.path("orderId").asString("");
            Instant entered = time(o.path("enteredTime").asString(""));
            Instant ended = time(o.path("closeTime").asString(""));
            result.add(new AccountDay.Entry(id, symbol(leg), leg.path("instruction").asString(""), type(o, linked), price(o), isExtended(o),
                    number(o, "quantity"), number(o, "filledQuantity"), executions(o, ended != null ? ended : entered), status(o), entered, ended,
                    refused.getOrDefault(id, "")));
        });
        return result;
    }

    private static AccountDay.Status status(JsonNode o) {
        String word = o.path("status").asString("");
        return OPEN.contains(word) ? AccountDay.Status.WORKING : switch (word) {
            case "FILLED" -> AccountDay.Status.FILLED;
            case "CANCELED" -> AccountDay.Status.CANCELLED;
            case "REPLACED" -> AccountDay.Status.REPLACED;
            case "EXPIRED" -> AccountDay.Status.EXPIRED;
            case "REJECTED" -> AccountDay.Status.REJECTED;
            default -> AccountDay.Status.UNKNOWN;
        };
    }

    /**
     * Oldest first. VERIFY: the names of the fields with the prices.
     *
     * @param otherwise when it was, if Schwab does not say
     */
    private static List<AccountDay.Execution> executions(JsonNode o, Instant otherwise) {
        List<AccountDay.Execution> result = new ArrayList<>();
        for (JsonNode activity : o.path("orderActivityCollection")) {
            for (JsonNode part : activity.path("executionLegs")) {
                Instant at = time(part.path("time").asString(""));
                if (number(part, "quantity").signum() > 0 && number(part, "price").signum() > 0) {
                    result.add(new AccountDay.Execution(number(part, "quantity"), number(part, "price"), at != null ? at : otherwise));
                }
            }
        }
        result.sort(Comparator.comparing(AccountDay.Execution::at, Comparator.nullsFirst(Comparator.naturalOrder())));
        return result;
    }

    /** @param n an order leg or a position. Funds that trade like stocks have a type of their own */
    private static boolean isStock(JsonNode n) {
        String kind = n.path("instrument").path("assetType").asString("EQUITY");
        return kind.equals("EQUITY") || kind.equals("COLLECTIVE_INVESTMENT");
    }

    private static String symbol(JsonNode n) {
        return n.path("instrument").path("symbol").asString("");
    }

    private static String type(JsonNode o, boolean linked) {
        return shortType(o.path("orderType").asString("")) + extras(o, linked);
    }

    private static long price(JsonNode o) {
        String type = o.path("orderType").asString("");
        return Px.of(number(o, type.startsWith("STOP") || type.startsWith("TRAILING_STOP") ? "stopPrice" : "price"));
    }

    private static boolean isExtended(JsonNode o) {
        return !o.path("session").asString("NORMAL").equals("NORMAL");
    }

    /** What a replacement sent by Genesis would lose: it only sends single day orders. */
    private static String extras(JsonNode o, boolean linked) {
        String duration = o.path("duration").asString("DAY");
        String session = o.path("session").asString("NORMAL");
        String special = o.path("specialInstruction").asString("");
        return (duration.equals("DAY") ? "" : duration.equals("GOOD_TILL_CANCEL") ? " GTC" : " " + duration.replace('_', ' '))
                + (session.equals("NORMAL") || session.equals("SEAMLESS") ? "" : " " + session)
                + (special.isEmpty() || special.equals("NONE") ? "" : " " + special.replace('_', ' '))
                + (linked || o.path("orderLegCollection").size() > 1 ? " LINKED" : "");
    }

    private static void each(JsonNode orders, Consumer<JsonNode> action) {
        each(orders, false, (o, linked) -> action.accept(o));
    }

    /**
     * Brackets nest: the exits are children of the entry, sometimes two levels down.
     *
     * @param action also gets whether the order hangs on another one
     */
    private static void each(JsonNode orders, boolean linked, BiConsumer<JsonNode, Boolean> action) {
        for (JsonNode o : orders) {
            action.accept(o, linked);
            each(o.path("childOrderStrategies"), true, action);
        }
    }

    /**
     * From when on orders must be read to have all that can matter on this day: those entered on it, and those that were
     * not over yet when it began.
     *
     * @param from where this list begins. That stays if an order that matters does not say when it was entered
     */
    static Instant since(JsonNode orders, LocalDate day, Instant from) {
        Instant midnight = day.atStartOfDay(FeedInfo.MARKET).toInstant();
        Instant result = midnight;
        for (JsonNode o : orders) {
            if (!wasOver(o, midnight)) {
                Instant entered = time(o.path("enteredTime").asString(""));
                if (entered == null) {
                    return from;
                }
                result = entered.isBefore(result) ? entered : result;
            }
        }
        return result;
    }

    /** Whether an order and all that hang on it had ended by then. */
    private static boolean wasOver(JsonNode o, Instant then) {
        for (JsonNode child : o.path("childOrderStrategies")) {
            if (!wasOver(child, then)) {
                return false;
            }
        }
        if (!o.has("orderId")) {
            // It only holds others together.
            return true;
        }
        Instant ended = time(o.path("closeTime").asString(""));
        return status(o) != AccountDay.Status.WORKING && status(o) != AccountDay.Status.UNKNOWN && ended != null && ended.isBefore(then);
    }

    /**
     * What a message on the stream says about an order. Schwab only documents that field 2 has the kind of message and field 3
     * has JSON. What is in that comes from messages that Schwabdev's documentation shows, and real ones fit it.
     * If it is different one day, there is no fill here, and the order list brings it a moment later.
     */
    static Activity activity(JsonNode content) {
        String what = content.path("2").asString("");
        JsonNode data = content.path("3");
        try {
            data = data.isString() ? Json.MAPPER.readTree(data.asString()) : data;
        } catch (RuntimeException e) {
            data = content.path("none");
        }
        // Only a word, because this is logged.
        return new Activity(what.matches("[A-Za-z_]{1,60}") ? what : "?", data.path("SchwabOrderID").asString(""),
                streamed(data.path("BaseEvent").path("OrderFillCompletedEventOrderLegQuantityInfo")));
    }

    /** Null unless all of it is there and makes sense. */
    private static Fill streamed(JsonNode event) {
        JsonNode order = event.path("OrderInfoForTransactionPosting");
        String symbol = order.path("Symbol").asString("");
        // Such as SellShort.
        String instruction = order.path("BuySellCode").asString("").replaceAll("(?<=[a-z])(?=[A-Z])", "_").toUpperCase(Locale.ROOT);
        BigDecimal shares = decimal(event.path("QuantityInfo").path("CumulativeQuantity"));
        BigDecimal price = decimal(event.path("QuantityInfo").path("AveragePrice"));
        BigDecimal ordered = decimal(order.path("Quantity"));
        return symbol.isEmpty() || !instruction.startsWith("BUY") && !instruction.startsWith("SELL") || shares.signum() <= 0 || price.signum() <= 0
                || shares.compareTo(ordered) > 0 ? null : new Fill(symbol, instruction, shares, ordered, price.setScale(4, RoundingMode.HALF_UP));
    }

    /** A number as whole units, and how many of their digits are decimals: twice that, plus one if it is negative. */
    private static BigDecimal decimal(JsonNode n) {
        long units = n.path("lo").asLong(0);
        int scale = n.path("signScale").asInt(0);
        return n.has("mid") || n.has("hi") || scale < 0 || scale > 56 || scale % 2 != 0 ? BigDecimal.ZERO : BigDecimal.valueOf(units, scale / 2);
    }

    static Set<String> ids(JsonNode orders) {
        Set<String> result = new HashSet<>();
        each(orders, o -> result.add(o.path("orderId").asString("")));
        return result;
    }

    /** Orders that were turned down, with Schwab's reason. */
    static Map<String, String> refused(JsonNode orders) {
        Map<String, String> result = new HashMap<>();
        each(orders, o -> {
            if (o.path("status").asString("").equals("REJECTED")) {
                String why = o.path("statusDescription").asString("");
                result.put(o.path("orderId").asString(""), why.isBlank() ? "Schwab gave no reason" : why);
            }
        });
        return result;
    }

    /** What every order has filled so far. */
    static Map<String, Fill> fills(JsonNode orders) {
        Map<String, Fill> result = new HashMap<>();
        each(orders, o -> {
            JsonNode leg = o.path("orderLegCollection").path(0);
            String symbol = leg.path("instrument").path("symbol").asString("");
            BigDecimal filled = number(o, "filledQuantity");
            if (symbol.isEmpty() || filled.signum() <= 0) {
                return;
            }
            BigDecimal shares = BigDecimal.ZERO;
            BigDecimal value = BigDecimal.ZERO;
            for (AccountDay.Execution e : executions(o, null)) {
                shares = shares.add(e.shares());
                value = value.add(e.shares().multiply(e.price()));
            }
            // An average over only some of the shares would be wrong, so then there is none.
            result.put(o.path("orderId").asString(""), new Fill(symbol, leg.path("instruction").asString(""), filled, number(o, "quantity"),
                    shares.compareTo(filled) == 0 && value.signum() > 0 ? value.divide(shares, 4, RoundingMode.HALF_UP) : null));
        });
        return result;
    }

    /** The order that matches a request, entered since it was sent, whatever its status. */
    static Optional<String> find(JsonNode orders, OrderRequest r, Instant sentAt, Set<String> known) {
        List<String> found = new ArrayList<>();
        for (JsonNode o : orders) {
            JsonNode leg = o.path("orderLegCollection").path(0);
            String id = o.path("orderId").asString("");
            Instant entered = time(o.path("enteredTime").asString(""));
            // Schwab's clock and ours can differ a little.
            boolean recent = entered == null || !entered.isBefore(sentAt.minusSeconds(10));
            if (recent && !id.isEmpty() && !known.contains(id)
                    && leg.path("instrument").path("symbol").asString("").equals(r.symbol())
                    && leg.path("instruction").asString("").equals(r.instruction().name())
                    && o.path("orderType").asString("").equals(r.type().name())
                    && o.path("session").asString("").equals(SchwabGateway.session(r.hours()))
                    && number(o, "quantity").compareTo(BigDecimal.valueOf(r.shares())) == 0
                    && (r.price() == 0 || Px.of(number(o, r.type() == OrderRequest.Type.STOP ? "stopPrice" : "price")) == r.price())) {
                found.add(id);
            }
        }
        return found.stream().findFirst();
    }

    /**
     * The trades of these days. Each has what was bought or sold, and one more entry for each kind of fee, also those that are 0.
     * Checked on 2026-12-30 with real ones: {@code time} is when it filled ({@code tradeDate} is often only the day), a cost
     * that was charged is negative, and the newest are there with their fees on the same day.
     */
    static BookedTrades booked(Collection<JsonNode> all, LocalDate first, LocalDate last) {
        List<JsonNode> sorted = new ArrayList<>(all);
        // Schwab only gives whole seconds, and lists the newest first.
        sorted.sort(Comparator.comparing((JsonNode t) -> time(t.path("time").asString("")), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingLong(t -> t.path("activityId").asLong(0)));
        List<BookedTrades.Trade> trades = new ArrayList<>();
        int leftOut = 0;
        for (JsonNode t : sorted) {
            Instant at = time(t.path("time").asString(""));
            LocalDate day = at == null ? null : at.atZone(FeedInfo.MARKET).toLocalDate();
            if (day != null && (day.isBefore(first) || day.isAfter(last))) {
                continue;
            }
            BigDecimal commission = BigDecimal.ZERO;
            BigDecimal fees = BigDecimal.ZERO;
            JsonNode stock = null;
            for (JsonNode part : t.path("transferItems")) {
                String fee = part.path("feeType").asString("");
                if (fee.equals("COMMISSION")) {
                    commission = commission.add(number(part, "cost"));
                } else if (!fee.isEmpty()) {
                    fees = fees.add(number(part, "cost"));
                } else if (isStock(part) && !symbol(part).isEmpty()) {
                    stock = part;
                }
            }
            if (at == null || stock == null || number(stock, "amount").signum() == 0 || number(stock, "price").signum() <= 0
                    || !t.path("status").asString("VALID").equals("VALID")) {
                leftOut++;
                continue;
            }
            String effect = stock.path("positionEffect").asString("");
            trades.add(new BookedTrades.Trade(at, symbol(stock), stock.path("instrument").path("assetType").asString("").equals("COLLECTIVE_INVESTMENT"),
                    number(stock, "amount"), number(stock, "price"), effect.equals("OPENING") ? Boolean.TRUE : effect.equals("CLOSING") ? Boolean.FALSE : null,
                    commission, fees));
        }
        return new BookedTrades(List.copyOf(trades), leftOut);
    }

    /** Schwab writes +0000, without a colon. Null if it cannot be read. */
    private static Instant time(String text) {
        for (DateTimeFormatter f : List.of(DateTimeFormatter.ISO_OFFSET_DATE_TIME, SCHWAB_TIME)) {
            try {
                return OffsetDateTime.parse(text, f).toInstant();
            } catch (DateTimeParseException e) {
                // Try the next form.
            }
        }
        return null;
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

    /** Also reads numbers written as text, which is how Schwab wants prices sent. */
    private static BigDecimal number(JsonNode n, String field) {
        return n.path(field).asDecimal(BigDecimal.ZERO);
    }
}
