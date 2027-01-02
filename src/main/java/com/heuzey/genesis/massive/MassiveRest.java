package com.heuzey.genesis.massive;

import com.heuzey.genesis.facts.Shares;
import com.heuzey.genesis.facts.Shorts;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.KeptSecret;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * The float and the short interest of all stocks, from Massive (formerly Polygon). Its free plan allows 5 requests a minute,
 * so both are read for all stocks at once, and only once a day.
 */
public final class MassiveRest {

    public static final URI BASE = URI.create("https://api.massive.com");
    /** The key in the Keychain. */
    public static final String KEY = "massive-key";
    /** Two reports come within this time, and each is out about ten days after the day that it is about. */
    private static final int SHORTS_DAYS = 40;
    /** After a failure, because every open stock would ask again and use up the requests of the next minute. */
    private static final Duration REST = Duration.ofMinutes(1);

    private final HttpClient http;
    private final URI base;
    private final KeptSecret key;
    private final Clock clock;
    /** Null before the first answer. */
    private Map<String, Shares> floats;
    private LocalDate floatsOn;
    private Map<String, Shorts> shorts;
    private LocalDate shortsOn;
    private volatile FeedEvent.State state;
    /** What went wrong last, and until when nothing is asked because of it, in nanoseconds. Null if all is well. */
    private IOException failure;
    private long restUntil;

    public MassiveRest(HttpClient http, URI base, SecretStore secrets, Clock clock) {
        this.http = http;
        this.base = base;
        this.clock = clock;
        key = new KeptSecret(secrets, KEY, "The float and the short interest need a free Massive key. Add it in Connections");
    }

    /** Reads the key again before the next request, and sends that even after a failure. */
    public synchronized void forget() {
        key.forget();
        failure = null;
    }

    /** How the last request went, or null before the first one. */
    public FeedEvent.State state() {
        return state;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), FeedInfo.MARKET);
    }

    /** By symbol. The first call each day takes a few seconds. */
    public synchronized Map<String, Shares> floats() throws IOException, InterruptedException {
        LocalDate today = today();
        if (floats == null || !today.equals(floatsOn)) {
            Map<String, Shares> read = new HashMap<>();
            int rows = 0;
            String next = "/stocks/vX/float?limit=5000&sort=ticker.asc";
            while (next != null) {
                JsonNode answer = get(next);
                for (JsonNode n : answer.path("results")) {
                    rows++;
                    long free = n.path("free_float").asLong(0);
                    LocalDate date = date(n, "effective_date");
                    if (free > 0 && date != null) {
                        read.put(symbol(n), new Shares(free, date));
                    }
                }
                next = next(answer);
            }
            check(read, rows);
            floats = Map.copyOf(read);
            floatsOn = today;
        }
        return floats;
    }

    public synchronized Map<String, Shorts> shorts() throws IOException, InterruptedException {
        LocalDate today = today();
        if (shorts == null || !today.equals(shortsOn)) {
            Map<String, Shorts> read = new HashMap<>();
            // The newest come first, and one answer has room for the last two reports.
            JsonNode rows = get("/stocks/v1/short-interest?settlement_date.gte=" + today.minusDays(SHORTS_DAYS) + "&limit=50000&sort=settlement_date.desc").path("results");
            for (JsonNode n : rows) {
                LocalDate date = date(n, "settlement_date");
                if (date != null) {
                    read.putIfAbsent(symbol(n), new Shorts(n.path("short_interest").asLong(0), date, n.path("days_to_cover").isNumber() ? n.path("days_to_cover").decimalValue() : null));
                }
            }
            check(read, rows.size());
            shorts = Map.copyOf(read);
            shortsOn = today;
        }
        return shorts;
    }

    private static String symbol(JsonNode n) {
        return ShareClass.withSlash(n.path("ticker").asString(""));
    }

    /** Null if there is none. Such a row is left out, because nobody could tell how old its number is. */
    private static LocalDate date(JsonNode n, String field) {
        try {
            return LocalDate.parse(n.path(field).asString(""));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** If not a single row could be used, the format has changed. */
    private void check(Map<String, ?> read, int rows) throws IOException {
        if (read.isEmpty() && rows > 0) {
            throw failed(new IOException("Massive's answer could not be read"));
        }
    }

    private IOException failed(IOException e) {
        failure = e;
        restUntil = System.nanoTime() + REST.toNanos();
        state = new FeedEvent.State(ServiceException.isPermanent(e) ? FeedEvent.Status.FAILED : FeedEvent.Status.RECONNECTING, e.getMessage() == null ? "No connection to Massive" : e.getMessage());
        return e;
    }

    /** The rest of the address only, so that the key never goes to another server. */
    private static String next(JsonNode answer) {
        String address = answer.path("next_url").asString("");
        if (address.isEmpty()) {
            return null;
        }
        URI next = URI.create(address);
        return next.getRawPath() + "?" + next.getRawQuery();
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        if (failure != null && restUntil - System.nanoTime() > 0) {
            throw failure;
        }
        failure = null;
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + key.get()).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw refusal(r.statusCode());
            }
            state = new FeedEvent.State(FeedEvent.Status.LIVE, "");
            return Json.MAPPER.readTree(r.body());
        } catch (SecretStore.Missing e) {
            throw e;
        } catch (IOException e) {
            throw failed(e);
        }
    }

    private static ServiceException refusal(int status) {
        return new ServiceException(status == 401 ? "Massive does not know this key" : status == 403 ? "This Massive plan does not have the float or the short interest"
                : status == 429 ? "Massive's free plan allows 5 requests a minute" : "Massive answered HTTP " + status, status == 401 || status == 403);
    }
}
