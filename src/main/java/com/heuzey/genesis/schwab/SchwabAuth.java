package com.heuzey.genesis.schwab;

import com.heuzey.genesis.net.Json;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Schwab's OAuth login: builds the browser URL, trades the code for tokens, and keeps them fresh. */
public final class SchwabAuth {

    /** Thrown when only a new browser login can help. */
    public static final class LoginRequired extends IOException {
        LoginRequired(String message) {
            super(message);
        }
    }

    public static final URI API = URI.create("https://api.schwabapi.com");
    /** Must match the registered value exactly, with no trailing slash. */
    public static final String CALLBACK = "https://127.0.0.1:8182";

    public static final String APP_KEY = "schwab-app-key";
    public static final String APP_SECRET = "schwab-app-secret";
    static final String TOKENS = "schwab-tokens";
    private static final Duration REFRESH_EARLY = Duration.ofMinutes(5);

    private final HttpClient http;
    private final URI api;
    private final SecretStore secrets;
    private final Clock clock;
    private Tokens tokens;
    private volatile boolean refused;

    public SchwabAuth(HttpClient http, URI api, SecretStore secrets, Clock clock) {
        this.http = http;
        this.api = api;
        this.secrets = secrets;
        this.clock = clock;
    }

    public static String newState() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** Contains the app key, so open it in the browser but do not print it. */
    public URI authorizeUrl(String state) throws IOException {
        return URI.create(api + "/v1/oauth/authorize?response_type=code&client_id=" + encode(secret(APP_KEY))
                + "&redirect_uri=" + encode(CALLBACK) + "&state=" + encode(state));
    }

    /** Pulls the code out of the address Schwab redirected to, after checking it answers our own request. */
    public static String codeFrom(String redirect, String expectedState) throws IOException {
        int q = redirect.indexOf('?');
        Map<String, String> params = new HashMap<>();
        for (String pair : (q < 0 ? "" : redirect.substring(q + 1).strip()).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                params.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        if (params.containsKey("error")) {
            throw new IOException("Schwab refused the login: " + params.get("error"));
        }
        if (!params.containsKey("code")) {
            throw new IOException("That address has no login code in it");
        }
        if (!expectedState.equals(params.get("state"))) {
            throw new IOException("The login answer does not match this login request. Start again");
        }
        return params.get("code");
    }

    public synchronized Tokens exchange(String code) throws IOException, InterruptedException {
        JsonNode body = post(Map.of("grant_type", "authorization_code", "code", code, "redirect_uri", CALLBACK));
        return save(body, null, clock.instant());
    }

    /** A valid access token, refreshed first if it is close to expiring. */
    public synchronized String accessToken() throws IOException, InterruptedException {
        try {
            String token = freshToken();
            refused = false;
            return token;
        } catch (LoginRequired e) {
            // Look in the Keychain again next time: there may be a new login by then.
            tokens = null;
            refused = true;
            throw e;
        }
    }

    private String freshToken() throws IOException, InterruptedException {
        Tokens t = current();
        if (clock.instant().isBefore(t.accessExpires().minus(REFRESH_EARLY))) {
            return t.access();
        }
        if (!clock.instant().isBefore(t.loginExpires())) {
            throw new LoginRequired("The Schwab login has ended");
        }
        JsonNode body = post(Map.of("grant_type", "refresh_token", "refresh_token", t.refresh()));
        return save(body, t.refresh(), t.loginAt()).access();
    }

    /** True if the last use of the login failed and only a new one can help. */
    public boolean isRefused() {
        return refused;
    }

    /** The stored tokens, without refreshing them. */
    public synchronized Tokens current() throws IOException {
        if (tokens == null) {
            tokens = Tokens.fromJson(secrets.read(TOKENS)
                    .orElseThrow(() -> new LoginRequired("Not logged in to Schwab")));
        }
        return tokens;
    }

    public synchronized void logout() throws IOException {
        tokens = null;
        secrets.delete(TOKENS);
    }

    private Tokens save(JsonNode body, String oldRefresh, Instant loginAt) throws IOException {
        String access = body.path("access_token").asString("");
        String refresh = body.path("refresh_token").asString(oldRefresh == null ? "" : oldRefresh);
        long seconds = body.path("expires_in").asLong(0);
        if (access.isEmpty() || refresh.isEmpty() || seconds <= 0) {
            throw new IOException("Schwab's token answer is missing fields");
        }
        tokens = new Tokens(access, refresh, clock.instant().plusSeconds(seconds), loginAt);
        secrets.write(TOKENS, tokens.toJson());
        refused = false;
        return tokens;
    }

    private JsonNode post(Map<String, String> form) throws IOException, InterruptedException {
        StringBuilder body = new StringBuilder();
        form.forEach((k, v) -> body.append(body.isEmpty() ? "" : "&").append(k).append('=').append(encode(v)));
        String basic = Base64.getEncoder().encodeToString(
                (secret(APP_KEY) + ":" + secret(APP_SECRET)).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(api + "/v1/oauth/token"))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 400 || r.statusCode() == 401) {
            // The body is not shown: it can repeat what was sent.
            throw new LoginRequired("Schwab rejected the login (HTTP " + r.statusCode()
                    + "). Log in again, and check the app key and secret if it repeats");
        }
        if (r.statusCode() != 200) {
            throw new IOException("Schwab's login service answered HTTP " + r.statusCode());
        }
        return Json.MAPPER.readTree(r.body());
    }

    private String secret(String name) throws IOException {
        return secrets.read(name).orElseThrow(() -> new IOException("No '" + name + "' stored"));
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
