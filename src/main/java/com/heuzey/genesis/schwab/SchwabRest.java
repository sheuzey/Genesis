package com.heuzey.genesis.schwab;

import com.heuzey.genesis.net.Json;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Reads from Schwab. It can only send GET requests, so it cannot place, change or cancel an order. */
public final class SchwabRest {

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

    private JsonNode get(String path) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(api + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + auth.accessToken())
                .header("Accept", "application/json")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IOException("Schwab answered HTTP " + r.statusCode() + " for " + path);
        }
        return Json.MAPPER.readTree(r.body());
    }
}
