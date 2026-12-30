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

    /** The last month, with one line per trading day, from regular hours only. */
    JsonNode dailyPrices(String symbol) throws IOException, InterruptedException {
        return prices(symbol, "periodType=month&period=1&frequencyType=daily&frequency=1&needExtendedHoursData=false");
    }

    /** The same between two moments. Schwab wants the period too, but the start decides, also when it is earlier than that. */
    JsonNode dailyPrices(String symbol, Instant from, Instant to) throws IOException, InterruptedException {
        return prices(symbol, "periodType=year&period=20&frequencyType=daily&frequency=1&startDate=" + from.toEpochMilli()
                + "&endDate=" + to.toEpochMilli() + "&needExtendedHoursData=false");
    }

    /**
     * Pre-market and after hours too.
     *
     * @param size 1, 5, 10, 15 or 30 minutes
     */
    public JsonNode minutePrices(String symbol, int size, Instant from, Instant to) throws IOException, InterruptedException {
        return prices(symbol, "periodType=day&period=1&frequencyType=minute&frequency=" + size + "&startDate=" + from.toEpochMilli()
                + "&endDate=" + to.toEpochMilli() + "&needExtendedHoursData=true");
    }

    private JsonNode prices(String symbol, String query) throws IOException, InterruptedException {
        return get("/marketdata/v1/pricehistory?symbol=" + URLEncoder.encode(symbol, StandardCharsets.UTF_8) + "&" + query, "the price history");
    }

    /** The account's positions. The hash comes from {@link #accountNumbers()}. */
    public JsonNode account(String hash) throws IOException, InterruptedException {
        return get("/trader/v1/accounts/" + hash + "?fields=positions", "the account");
    }

    /**
     * Orders entered since then. Schwab takes long to answer with many of them: 1.3 seconds for those of 60 days, and
     * 0.3 for those of one day.
     */
    public JsonNode orders(String hash, Instant from) throws IOException, InterruptedException {
        return get("/trader/v1/accounts/" + hash + "/orders?fromEnteredTime=" + TIME.format(from)
                + "&toEnteredTime=" + TIME.format(Instant.now().plus(1, ChronoUnit.DAYS)), "orders");
    }

    /**
     * What was bought and sold between two moments, with the fees. Schwab answers with at most 3,000, and allows
     * no more than a year. It took 0.8 seconds for 40 days.
     */
    JsonNode trades(String hash, Instant from, Instant to) throws IOException, InterruptedException {
        return get("/trader/v1/accounts/" + hash + "/transactions?startDate=" + TIME.format(from) + "&endDate=" + TIME.format(to) + "&types=TRADE", "the trades");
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
