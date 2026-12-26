package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.net.Json;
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

    /** Alpaca answered, but not with the data. */
    public static final class Refused extends IOException {
        private final int status;

        Refused(int status, String name, String why) {
            super("Alpaca answered HTTP " + status + " for " + name + (why.isEmpty() ? "" : ": " + why));
            this.status = status;
        }

        /** True for wrong keys, or for data that this account does not have. */
        public boolean permanent() {
            return status == 401 || status == 403;
        }
    }

    private record Keys(String id, String secret) {
    }

    private final HttpClient http;
    private final URI base;
    private final SecretStore secrets;
    /** Reading the Keychain starts a program each time, so they are kept while they work. */
    private volatile Keys keys;

    public AlpacaRest(HttpClient http, URI base, SecretStore secrets) {
        this.http = http;
        this.base = base;
        this.secrets = secrets;
    }

    /** @param name what to call this in an error */
    JsonNode get(String path, String name) throws IOException, InterruptedException {
        Keys k = keys;
        if (k == null) {
            k = new Keys(key(AlpacaStream.KEY_ID), key(AlpacaStream.SECRET));
            keys = k;
        }
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))
                .header("APCA-API-KEY-ID", k.id).header("APCA-API-SECRET-KEY", k.secret).header("Accept", "application/json")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 200) {
            return Json.MAPPER.readTree(r.body());
        }
        Refused refused = new Refused(r.statusCode(), name, message(r.body()));
        if (refused.permanent()) {
            keys = null;
        }
        throw refused;
    }

    private String key(String name) throws IOException {
        return secrets.read(name).orElseThrow(() -> new SecretStore.Missing("No Alpaca keys stored"));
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
