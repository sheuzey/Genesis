package com.heuzey.genesis.schwab;

import com.heuzey.genesis.net.Json;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** Reads from Schwab. It can only send GET requests, so it cannot place, change or cancel an order. */
public final class SchwabRest {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final HttpClient http;
    private final URI api;
    private final SchwabAuth auth;

    public SchwabRest(HttpClient http, URI api, SchwabAuth auth) {
        this.http = http;
        this.api = api;
        this.auth = auth;
    }

    public JsonNode userPreference() throws IOException, InterruptedException {
        return get("/trader/v1/userPreference");
    }

    public JsonNode accountNumbers() throws IOException, InterruptedException {
        return get("/trader/v1/accounts/accountNumbers");
    }

    public JsonNode equityHours() throws IOException, InterruptedException {
        return get("/marketdata/v1/markets?markets=equity");
    }

    /** One line per trading day for the last month, from regular hours only. */
    public JsonNode dailyPrices(String symbol) throws IOException, InterruptedException {
        return get("/marketdata/v1/pricehistory?symbol=" + URLEncoder.encode(symbol, StandardCharsets.UTF_8)
                + "&periodType=month&period=1&frequencyType=daily&frequency=1&needExtendedHoursData=false");
    }

    /** The account's positions. The hash comes from {@link #accountNumbers()}. */
    public JsonNode account(String hash) throws IOException, InterruptedException {
        return get("/trader/v1/accounts/" + hash + "?fields=positions", "the account");
    }

    /** Orders entered in the last 60 days, which covers working good-till-cancelled orders. */
    public JsonNode orders(String hash) throws IOException, InterruptedException {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        return get("/trader/v1/accounts/" + hash + "/orders?fromEnteredTime=" + TIME.format(now.minus(60, ChronoUnit.DAYS))
                + "&toEnteredTime=" + TIME.format(now.plus(1, ChronoUnit.DAYS)), "orders");
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        return get(path, path);
    }

    /** @param name what to call this in an error, since the path can hold the account hash */
    private JsonNode get(String path, String name) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(api + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + auth.accessToken())
                .header("Accept", "application/json")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IOException("Schwab answered HTTP " + r.statusCode() + " for " + name);
        }
        return Json.MAPPER.readTree(r.body());
    }
}
