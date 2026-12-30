package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.OrderGateway;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.orders.OrderRequest.Type;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends real orders to Schwab. This is the only class that can. The app makes one only after the user
 * has clicked Go live in the running window.
 *
 * <p>Each call sends one request, once. Without a clear answer the result is {@link Unknown}, never a second try.
 */
public final class SchwabGateway implements OrderGateway {

    /** What Schwab thinks of an order that was not placed. */
    public record Preview(boolean accepted, List<String> messages) {
    }

    private static final Pattern ORDER_ID = Pattern.compile("/orders/(\\d+)/?$");

    private final HttpClient http;
    private final URI api;
    private final SchwabAuth auth;
    private final SchwabRest rest;
    private final SchwabAccount account;
    private final Duration patience;

    public SchwabGateway(HttpClient http, URI api, SchwabAuth auth, SchwabRest rest, SchwabAccount account) {
        this(http, api, auth, rest, account, Duration.ofSeconds(10));
    }

    SchwabGateway(HttpClient http, URI api, SchwabAuth auth, SchwabRest rest, SchwabAccount account, Duration patience) {
        this.http = http;
        this.api = api;
        this.auth = auth;
        this.rest = rest;
        this.account = account;
        this.patience = patience;
    }

    @Override
    public Result place(OrderRequest request) {
        return send("POST", "/orders", json(request), null);
    }

    @Override
    public Result replace(String id, OrderRequest request) {
        return isId(id) ? send("PUT", "/orders/" + id, json(request), null) : new Rejected("Not an order number");
    }

    @Override
    public Result cancel(String id) {
        return isId(id) ? send("DELETE", "/orders/" + id, null, id) : new Rejected("Not an order number");
    }

    @Override
    public Optional<String> find(OrderRequest request, Instant sentAt, Set<String> known) throws Exception {
        return SchwabMessages.find(rest.orders(account.hash(), sentAt.minus(1, ChronoUnit.HOURS)), request, sentAt, known);
    }

    /** Asks Schwab to check an order without placing it. */
    public Preview preview(OrderRequest request) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(request("POST", "/previewOrder", json(request)), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() / 100 != 2) {
            return new Preview(false, List.of(reason(r)));
        }
        JsonNode checks = read(r.body()).path("orderValidationResult");
        List<String> messages = new ArrayList<>();
        for (String kind : List.of("rejects", "reviews", "warns", "alerts")) {
            for (JsonNode m : checks.path(kind)) {
                String text = m.path("activityMessage").asString(m.path("message").asString("no reason given"));
                messages.add(kind + ": " + account.hide(text));
            }
        }
        if (!checks.isObject()) {
            messages.add("Schwab gave no verdict");
        }
        return new Preview(checks.isObject() && checks.path("rejects").isEmpty(), messages);
    }

    /** @param id the answer's order number, or null if Schwab assigns a new one */
    private Result send(String method, String path, String body, String id) {
        HttpRequest request;
        try {
            request = request(method, path, body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Rejected("Not sent: interrupted");
        } catch (Exception e) {
            return new Rejected("Not sent: " + (e instanceof IOException && e.getMessage() != null ? account.hide(e.getMessage())
                    : e.getClass().getSimpleName()));
        }
        HttpResponse<String> r;
        try {
            r = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException | HttpConnectTimeoutException e) {
            // There never was a connection, so nothing can have arrived.
            return new Rejected("Not sent: Schwab cannot be reached");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Unknown("Interrupted");
        } catch (IOException e) {
            return new Unknown(e.getClass().getSimpleName());
        }
        int status = r.statusCode();
        if (status / 100 == 2) {
            if (id != null) {
                return new Accepted(id);
            }
            Matcher m = ORDER_ID.matcher(r.headers().firstValue("Location").orElse(""));
            return m.find() ? new Accepted(m.group(1)) : new Unknown("Accepted without an order number");
        }
        // A server error can come after the order was taken. Only a clear refusal counts as one.
        return status / 100 == 4 && status != 408 ? new Rejected(reason(r)) : new Unknown(reason(r));
    }

    private HttpRequest request(String method, String path, String body) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(api + "/trader/v1/accounts/" + account.hash() + path))
                .timeout(patience)
                .header("Authorization", "Bearer " + auth.accessToken())
                .header("Accept", "application/json");
        if (body == null) {
            return b.method(method, HttpRequest.BodyPublishers.noBody()).build();
        }
        return b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body)).build();
    }

    /** Schwab's own words if it gave any. */
    private String reason(HttpResponse<String> r) {
        JsonNode body = read(r.body());
        List<String> parts = new ArrayList<>();
        add(parts, body.path("message"));
        add(parts, body.path("error"));
        for (JsonNode e : body.path("errors")) {
            add(parts, e);
            add(parts, e.path("detail"));
            add(parts, e.path("message"));
        }
        String text = parts.isEmpty() ? "Schwab answered HTTP " + r.statusCode() : String.join(". ", parts);
        text = account.hide(text);
        return text.length() > 300 ? text.substring(0, 300) + "…" : text;
    }

    private static void add(List<String> parts, JsonNode text) {
        if (text.isString() && !text.asString().isBlank() && !parts.contains(text.asString())) {
            parts.add(text.asString());
        }
    }

    private static JsonNode read(String body) {
        try {
            JsonNode n = Json.MAPPER.readTree(body);
            return n == null ? Json.MAPPER.createObjectNode() : n;
        } catch (RuntimeException e) {
            return Json.MAPPER.createObjectNode();
        }
    }

    private static boolean isId(String id) {
        return id != null && id.matches("\\d+");
    }

    static String json(OrderRequest r) {
        ObjectNode order = Json.MAPPER.createObjectNode()
                .put("session", session(r.hours()))
                .put("duration", "DAY")
                .put("orderType", r.type().name());
        if (r.type() == Type.LIMIT) {
            order.put("price", Px.format(r.price()));
        } else if (r.type() == Type.STOP) {
            order.put("stopPrice", Px.format(r.price()));
        }
        order.put("orderStrategyType", "SINGLE");
        ObjectNode leg = order.putArray("orderLegCollection").addObject();
        leg.put("instruction", r.instruction().name()).put("quantity", r.shares());
        leg.putObject("instrument").put("symbol", r.symbol()).put("assetType", "EQUITY");
        return order.toString();
    }

    static String session(Hours hours) {
        return hours == Hours.EXT ? "SEAMLESS" : "NORMAL";
    }
}
