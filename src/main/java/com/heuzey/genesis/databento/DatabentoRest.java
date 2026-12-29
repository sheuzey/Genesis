package com.heuzey.genesis.databento;

import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.KeptSecret;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/** Databento's data from the past. Every download costs money by its size, so ask {@link #cost} first. */
public final class DatabentoRest {

    public static final URI BASE = URI.create("https://hist.databento.com");

    private final HttpClient http;
    private final URI base;
    private final KeptSecret key;

    public DatabentoRest(HttpClient http, URI base, SecretStore secrets) {
        this.http = http;
        this.base = base;
        key = new KeptSecret(secrets, DatabentoStream.KEY, DatabentoStream.NO_KEY);
    }

    /** Schwab writes BRK/B where Databento writes BRK.B. */
    static String plain(String symbol) {
        return symbol.replace('/', '.');
    }

    /** In dollars. Asking is free. */
    BigDecimal cost(String schema, String symbol, Instant from, Instant to) throws IOException, InterruptedException {
        HttpResponse<InputStream> r = http.send(request("/v0/metadata.get_cost?" + what(schema, symbol, from, to), Duration.ofSeconds(30)).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = checked(r, "the cost")) {
            return Json.MAPPER.readTree(body).decimalValue();
        } catch (JacksonException e) {
            throw new IOException("Databento's answer about the cost is not one that Genesis knows");
        }
    }

    /** Saves the records to a file. */
    void download(String schema, String symbol, Instant from, Instant to, Path file) throws IOException, InterruptedException {
        HttpRequest request = request("/v0/timeseries.get_range", Duration.ofMinutes(2)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(what(schema, symbol, from, to) + "&encoding=dbn&compression=none")).build();
        try (InputStream body = checked(http.send(request, HttpResponse.BodyHandlers.ofInputStream()), schema)) {
            Files.copy(body, file);
        }
    }

    private HttpRequest.Builder request(String path, Duration timeout) throws IOException {
        String login = Base64.getEncoder().encodeToString((key.get() + ":").getBytes(StandardCharsets.UTF_8));
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout).header("Authorization", "Basic " + login);
    }

    private static String what(String schema, String symbol, Instant from, Instant to) {
        return "dataset=" + DatabentoStream.DATASET + "&schema=" + schema + "&stype_in=raw_symbol&symbols=" + URLEncoder.encode(plain(symbol), StandardCharsets.UTF_8)
                + "&start=" + nanos(from) + "&end=" + nanos(to);
    }

    static long nanos(Instant at) {
        return at.getEpochSecond() * 1_000_000_000L + at.getNano();
    }

    private InputStream checked(HttpResponse<InputStream> r, String name) throws IOException {
        if (r.statusCode() / 100 == 2) {
            return r.body();
        }
        boolean permanent = r.statusCode() / 100 == 4 && r.statusCode() != 429;
        if (r.statusCode() == 401) {
            key.forget();
        }
        String why;
        try (InputStream body = r.body()) {
            JsonNode detail = Json.MAPPER.readTree(body).path("detail");
            why = detail.path("message").asString(detail.asString(""));
        } catch (JacksonException e) {
            why = "";
        }
        throw new ServiceException("Databento answered HTTP " + r.statusCode() + " for " + name + (why.isEmpty() ? "" : ": " + why), permanent);
    }
}
