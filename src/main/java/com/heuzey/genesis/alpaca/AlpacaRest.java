package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.KeptSecret;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Alpaca's web requests, for data from the past. Its free plan allows 200 a minute. */
public final class AlpacaRest {

    public static final URI BASE = URI.create("https://data.alpaca.markets");

    private final HttpClient http;
    private final URI base;
    private final KeptSecret id;
    private final KeptSecret secret;

    public AlpacaRest(HttpClient http, URI base, SecretStore secrets) {
        this.http = http;
        this.base = base;
        id = new KeptSecret(secrets, AlpacaStream.KEY_ID, AlpacaStream.NO_KEYS);
        secret = new KeptSecret(secrets, AlpacaStream.SECRET, AlpacaStream.NO_KEYS);
    }

    /** Reads the keys again before the next request. */
    public void forget() {
        id.forget();
        secret.forget();
    }

    /** @param name what to call this in an error */
    JsonNode get(String path, String name) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))
                .header("APCA-API-KEY-ID", id.get()).header("APCA-API-SECRET-KEY", secret.get()).header("Accept", "application/json")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 200) {
            return Json.MAPPER.readTree(r.body());
        }
        // Wrong keys, or data that this account does not have.
        boolean permanent = r.statusCode() == 401 || r.statusCode() == 403;
        if (permanent) {
            forget();
        }
        String why = message(r.body());
        throw new ServiceException("Alpaca answered HTTP " + r.statusCode() + " for " + name + (why.isEmpty() ? "" : ": " + why), permanent);
    }

    private static String message(String body) {
        try {
            return Json.MAPPER.readTree(body).path("message").asString("");
        } catch (JacksonException e) {
            return "";
        }
    }

    /** Schwab writes BRK/B where Alpaca writes BRK.B. */
    static String plain(String symbol) {
        return symbol.replace('/', '.');
    }

    /** For an address. */
    static String symbol(String symbol) {
        return URLEncoder.encode(plain(symbol), StandardCharsets.UTF_8);
    }
}
