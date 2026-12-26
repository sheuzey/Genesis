package com.heuzey.genesis.marketnews;

import com.heuzey.genesis.net.Json;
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

    /** MarketNewsAPI answered, but not with the news. */
    public static final class Refused extends IOException {
        private final int status;
        private final String code;

        Refused(int status, String code) {
            super(status == 401 ? "MarketNewsAPI does not know this key"
                    : code.equals("daily_limit_reached") ? "MarketNewsAPI's requests for today are used up. The live news goes on"
                    : "MarketNewsAPI answered HTTP " + status + (code.isEmpty() ? "" : ", " + code));
            this.status = status;
            this.code = code;
        }

        /** True if trying again soon cannot help. */
        public boolean permanent() {
            return status == 401 || status == 403 || code.equals("daily_limit_reached");
        }
    }

    private final HttpClient http;
    private final URI base;
    private final SecretStore secrets;
    /** Reading the Keychain starts a program each time, so it is kept until {@link #forget}. */
    private volatile String key;

    public MarketNewsRest(HttpClient http, URI base, SecretStore secrets) {
        this.http = http;
        this.base = base;
        this.secrets = secrets;
    }

    /** Reads the key again before the next request. */
    public void forget() {
        key = null;
    }

    String key() throws IOException {
        String k = key;
        if (k == null) {
            k = secrets.read(KEY).orElseThrow(() -> new SecretStore.Missing("Press releases need a MarketNewsAPI key. Add it in Connections"));
            key = k;
        }
        return k;
    }

    /** @param query for example {@code tickers=AAPL&limit=100} */
    JsonNode news(String query) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/news?" + query)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + key()).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new Refused(r.statusCode(), code(r.body()));
        }
        return Json.MAPPER.readTree(r.body());
    }

    private static String code(String body) {
        try {
            return Json.MAPPER.readTree(body).path("error").path("code").asString("");
        } catch (JacksonException e) {
            return "";
        }
    }
}
