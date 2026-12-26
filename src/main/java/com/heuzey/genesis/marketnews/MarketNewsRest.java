package com.heuzey.genesis.marketnews;

import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.KeptSecret;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** MarketNewsAPI's web requests. Its trial allows 250 a day, so ask only for what the stream cannot bring. */
public final class MarketNewsRest {

    public static final URI BASE = URI.create("https://api.marketnewsapi.com");
    /** The key in the Keychain. */
    public static final String KEY = "marketnewsapi-key";

    private final HttpClient http;
    private final URI base;
    private final KeptSecret key;

    public MarketNewsRest(HttpClient http, URI base, SecretStore secrets) {
        this.http = http;
        this.base = base;
        key = new KeptSecret(secrets, KEY, "Press releases need a MarketNewsAPI key. Add it in Connections");
    }

    /** Reads the key again before the next request. */
    public void forget() {
        key.forget();
    }

    String key() throws IOException {
        return key.get();
    }

    /** @param query for example {@code tickers=AAPL&limit=100} */
    JsonNode news(String query) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/news?" + query)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + key()).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw refusal(r.statusCode(), code(r.body()));
        }
        return Json.MAPPER.readTree(r.body());
    }

    private static ServiceException refusal(int status, String code) {
        boolean limit = code.equals("daily_limit_reached");
        return new ServiceException(status == 401 ? "MarketNewsAPI does not know this key"
                : limit ? "MarketNewsAPI's requests for today are used up. The live news goes on"
                : "MarketNewsAPI answered HTTP " + status + (code.isEmpty() ? "" : ", " + code), status == 401 || status == 403 || limit);
    }

    private static String code(String body) {
        try {
            return Json.MAPPER.readTree(body).path("error").path("code").asString("");
        } catch (JacksonException e) {
            return "";
        }
    }
}
