package com.heuzey.genesis.testing;

import com.heuzey.genesis.net.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A pretend Schwab on this computer that takes orders over HTTP, and can misbehave on request. */
public final class FakeSchwab implements AutoCloseable {

    public static final String NUMBER = "98765432";
    public static final String HASH = "ABCDEF0123456789HASH";

    /** What goes wrong with the next order, change or cancel. */
    public enum Fault {
        NONE, REFUSED, DROPPED_BEFORE, DROPPED_AFTER, HANGS_AFTER, SERVER_ERROR_AFTER, NO_ORDER_NUMBER, REJECTED_LATER
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ").withZone(ZoneOffset.UTC);

    /** Every order request: method, path after the account, and body. */
    public final List<String> writes = new CopyOnWriteArrayList<>();
    public volatile Fault next = Fault.NONE;
    /** Market orders fill at once at this price. Null leaves them working. */
    public volatile String fillMarketsAt = "100.00";
    /** Leaves new orders out of the list, as a slow server would. */
    public volatile boolean slowToList;
    /** How many trades one answer has at most. */
    public volatile int mostTrades = 3_000;
    /** Answers with an error when asked for the trades. */
    public volatile boolean failTrades;
    /** The dates that the trades were asked for. */
    public final List<String> tradeReads = new CopyOnWriteArrayList<>();
    private final List<JsonNode> trades = new CopyOnWriteArrayList<>();
    private final Map<Long, ObjectNode> orders = new LinkedHashMap<>();
    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
    private long lastId = 1000;
    private long position;
    private String average = "0";

    public FakeSchwab() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/", x -> {
            try {
                handle(x);
            } catch (RuntimeException e) {
                e.printStackTrace();
            } finally {
                x.close();
            }
        });
        server.start();
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public synchronized void hold(long shares, String price) {
        position = shares;
        average = price;
    }

    public synchronized long position() {
        return position;
    }

    public synchronized String status(String id) {
        return orders.get(Long.parseLong(id)).path("status").asString();
    }

    /** An order placed somewhere else, such as in thinkorswim. */
    public synchronized String add(String json) {
        ObjectNode o = (ObjectNode) Json.MAPPER.readTree(json);
        return String.valueOf(enter(o, "WORKING"));
    }

    public synchronized void fill(String id) {
        ObjectNode o = orders.get(Long.parseLong(id));
        fill(o, o.path("price").asString(fillMarketsAt));
    }

    private void fill(ObjectNode o, String price) {
        long shares = o.path("remainingQuantity").asLong();
        String instruction = o.path("orderLegCollection").path(0).path("instruction").asString();
        position += instruction.startsWith("BUY") ? shares : -shares;
        average = position == 0 ? "0" : price;
        o.put("status", "FILLED").put("filledQuantity", shares).put("remainingQuantity", 0);
        o.set("orderActivityCollection", Json.MAPPER.readTree("[{\"activityType\":\"EXECUTION\",\"executionLegs\":[{\"quantity\":"
                + shares + ",\"price\":" + price + "}]}]"));
    }

    /** Something that Schwab booked, in its own form. */
    public void book(String trade) {
        trades.add(Json.MAPPER.readTree(trade));
    }

    /**
     * A fill as Schwab books it, with an entry for each kind of fee.
     *
     * @param time   such as 2026-01-05T14:30:00+0000
     * @param shares negative when sold
     * @param effect OPENING or CLOSING
     * @param fees   as text, negative when charged: commission and SEC fee
     */
    public void book(long number, String time, String symbol, int shares, String price, String effect, String... fees) {
        String cash = "{\"instrument\":{\"assetType\":\"CURRENCY\",\"symbol\":\"CURRENCY_USD\"},\"amount\":0.0,\"cost\":%s,\"feeType\":\"%s\"},";
        book("{\"activityId\":" + number + ",\"time\":\"" + time + "\",\"accountNumber\":\"" + NUMBER + "\",\"type\":\"TRADE\",\"status\":\"VALID\","
                + "\"tradeDate\":\"" + time.replaceAll("T.*", "T05:00:00+0000") + "\",\"orderId\":" + number + ",\"transferItems\":["
                + cash.formatted(fees[0], "COMMISSION") + cash.formatted(fees[1], "SEC_FEE") + cash.formatted("0.0", "TAF_FEE")
                + "{\"instrument\":{\"assetType\":\"EQUITY\",\"symbol\":\"" + symbol + "\",\"type\":\"COMMON_STOCK\"},\"amount\":" + shares + ".0,\"cost\":0,"
                + "\"price\":" + price + ",\"positionEffect\":\"" + effect + "\"}]}");
    }

    private String booked(String query) {
        tradeReads.add(query);
        Instant from = Instant.parse(query.replaceAll(".*startDate=([^&]+).*", "$1"));
        Instant to = Instant.parse(query.replaceAll(".*endDate=([^&]+).*", "$1"));
        ArrayNode all = Json.MAPPER.createArrayNode();
        trades.reversed().stream().filter(t -> {
            Instant at = Instant.from(TIME.parse(t.path("time").asString()));
            return !at.isBefore(from) && !at.isAfter(to);
        }).limit(mostTrades).forEach(all::add);
        return all.toString();
    }

    private long enter(ObjectNode o, String status) {
        long id = ++lastId;
        o.put("orderId", id).put("status", status).put("enteredTime", TIME.format(Instant.now()));
        JsonNode quantity = o.path("orderLegCollection").path(0).path("quantity");
        o.set("quantity", quantity);
        o.set("remainingQuantity", quantity);
        orders.put(id, o);
        return id;
    }

    private void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String prefix = "/trader/v1/accounts/" + HASH;
        if (path.equals("/trader/v1/accounts/accountNumbers")) {
            answer(x, 200, "[{\"accountNumber\":\"" + NUMBER + "\",\"hashValue\":\"" + HASH + "\"}]");
        } else if (!path.startsWith(prefix)) {
            answer(x, 404, "{\"message\":\"Unknown path\"}");
        } else if (x.getRequestMethod().equals("GET")) {
            String query = x.getRequestURI().getQuery();
            answer(x, failTrades && path.endsWith("/transactions") ? 500 : 200, path.endsWith("/orders") ? list(query) : path.endsWith("/transactions") ? booked(query) : account());
        } else {
            write(x, path.substring(prefix.length()), body);
        }
    }

    private synchronized String list(String query) {
        Instant from = Instant.parse(query.replaceAll(".*fromEnteredTime=([^&]+).*", "$1")).truncatedTo(ChronoUnit.SECONDS);
        ArrayNode all = Json.MAPPER.createArrayNode();
        orders.values().stream().filter(o -> !Instant.from(TIME.parse(o.path("enteredTime").asString())).isBefore(from))
                .filter(o -> !slowToList || !o.path("status").asString().equals("WORKING")).forEach(all::add);
        return all.toString();
    }

    private synchronized String account() {
        return position == 0 ? "{\"securitiesAccount\":{\"accountNumber\":\"" + NUMBER + "\"}}"
                : "{\"securitiesAccount\":{\"accountNumber\":\"" + NUMBER + "\",\"positions\":[{\"longQuantity\":" + Math.max(0, position)
                + ",\"shortQuantity\":" + Math.max(0, -position) + ",\"averagePrice\":" + average + ",\"instrument\":{\"symbol\":\"TEST\"}}]}}";
    }

    private void write(HttpExchange x, String path, String body) throws IOException {
        writes.add(x.getRequestMethod() + " " + path + (body.isEmpty() ? "" : " " + body));
        if (path.equals("/previewOrder")) {
            boolean bad = body.contains("SELL_SHORT");
            answer(x, 200, "{\"orderId\":0,\"orderValidationResult\":{\"rejects\":[" + (bad
                    ? "{\"validationRuleName\":\"X\",\"activityMessage\":\"No shares to borrow in " + NUMBER + "\",\"originalSeverity\":\"REJECT\"}" : "")
                    + "],\"warns\":[]}}");
            return;
        }
        Fault fault = next;
        next = Fault.NONE;
        if (fault == Fault.REFUSED) {
            answer(x, 400, "{\"message\":\"Too many shares for account " + NUMBER + "\",\"errors\":[\"Check the quantity\"]}");
            return;
        }
        if (fault == Fault.DROPPED_BEFORE) {
            return;
        }
        long id = 0;
        synchronized (this) {
            if (!x.getRequestMethod().equals("POST")) {
                ObjectNode old = orders.get(Long.parseLong(path.substring("/orders/".length())));
                if (old == null || !old.path("status").asString().equals("WORKING")) {
                    answer(x, 400, "{\"message\":\"Order cannot be changed\"}");
                    return;
                }
                old.put("status", x.getRequestMethod().equals("PUT") ? "REPLACED" : "CANCELED");
            }
            if (!x.getRequestMethod().equals("DELETE")) {
                ObjectNode o = (ObjectNode) Json.MAPPER.readTree(body);
                id = enter(o, fault == Fault.REJECTED_LATER ? "REJECTED" : "WORKING");
                if (fault == Fault.REJECTED_LATER) {
                    o.put("statusDescription", "Not enough buying power in " + NUMBER);
                } else if (o.path("orderType").asString().equals("MARKET") && fillMarketsAt != null) {
                    fill(o, fillMarketsAt);
                }
            }
        }
        switch (fault) {
            case DROPPED_AFTER -> {
            }
            case HANGS_AFTER -> {
                try {
                    Thread.sleep(3_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            case SERVER_ERROR_AFTER -> answer(x, 500, "{\"message\":\"Internal error\"}");
            default -> {
                if (id > 0 && fault != Fault.NO_ORDER_NUMBER) {
                    x.getResponseHeaders().set("Location", uri() + "/trader/v1/accounts/" + HASH + "/orders/" + id);
                }
                answer(x, id > 0 ? 201 : 200, "");
            }
        }
    }

    private static void answer(HttpExchange x, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            x.getResponseBody().write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
