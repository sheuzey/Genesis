package com.heuzey.genesis.sec;

import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.KeptSecret;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * The SEC's free service for company filings. It has no keys, but wants every program to name a person to write to. So
 * nothing is asked before the user has given an email address, and it goes to the SEC only.
 */
public final class SecRest {

    /** Where the filings of a company are listed. */
    public static final URI DATA = URI.create("https://data.sec.gov");
    /** Where the documents are, and the list of all companies. */
    public static final URI SITE = URI.create("https://www.sec.gov");
    /** The user's email address in the Keychain. */
    public static final String CONTACT = "sec-contact";
    private static final Duration COMPANIES_LAST = Duration.ofDays(1);
    /** It blocks who asks too often, until they have been quiet for this long. */
    static final Duration REST = Duration.ofMinutes(10);

    /** The SEC answered, but not with the data. */
    static final class Refused extends ServiceException {
        private final int status;

        Refused(int status) {
            super(status == 403 ? "The SEC refused the request. Check the contact email in Connections" : "The SEC answered HTTP " + status, status == 403);
            this.status = status;
        }

        boolean needsRest() {
            return status == 403 || status == 429;
        }
    }

    /** @param size what was sent, in bytes */
    record Answer(JsonNode json, int size) {
    }

    private final HttpClient http;
    private final URI data;
    private final URI site;
    private final KeptSecret contact;
    /** The SEC's number of each company, by symbol. */
    private Map<String, Integer> companies = Map.of();
    private long companiesUntil = System.nanoTime();
    /** Makes all requests go one after the other, whoever asks. */
    private final Object turn = new Object();
    /** Why the SEC wants no requests now, and until when, in nanoseconds. Null if it takes them. */
    private Refused blocked;
    private long blockedUntil;

    public SecRest(HttpClient http, URI data, URI site, SecretStore secrets) {
        this.http = http;
        this.data = data;
        this.site = site;
        contact = new KeptSecret(secrets, CONTACT, "SEC filings need a contact email. Add it in Connections");
    }

    /** Reads the address again before the next request, and sends that even after a refusal. */
    public void forget() {
        contact.forget();
        synchronized (turn) {
            blocked = null;
        }
    }

    /** Null if the SEC does not know the symbol. */
    synchronized Integer company(String symbol) throws IOException, InterruptedException {
        if (companies.isEmpty() || System.nanoTime() - companiesUntil > 0) {
            Map<String, Integer> read = new HashMap<>();
            for (JsonNode n : get(site, "/files/company_tickers.json").json) {
                read.put(plain(n.path("ticker").asString("")), n.path("cik_str").asInt());
            }
            companies = read;
            companiesUntil = System.nanoTime() + COMPANIES_LAST.toNanos();
        }
        return companies.get(plain(symbol));
    }

    /** The SEC writes BRK-B where Schwab writes BRK/B. */
    private static String plain(String symbol) {
        return symbol.toUpperCase(Locale.ROOT).replaceAll("[/.]", "-");
    }

    /** @param file from {@link #first} or from an answer to it */
    Answer filings(String file) throws IOException, InterruptedException {
        return get(data, "/submissions/" + file);
    }

    static String first(int company) {
        return "CIK%010d.json".formatted(company);
    }

    /**
     * All that a company has reported for one number, such as its cash.
     *
     * @param tag the name that it has in the reports by US rules
     * @return null if the company never reported it
     */
    JsonNode reported(int company, String tag) throws IOException, InterruptedException {
        try {
            return get(data, "/api/xbrl/companyconcept/CIK%010d/us-gaap/%s.json".formatted(company, tag)).json;
        } catch (Refused e) {
            if (e.status == 404) {
                return null;
            }
            throw e;
        }
    }

    private Answer get(URI base, String path) throws IOException, InterruptedException {
        synchronized (turn) {
            if (blocked != null && blockedUntil - System.nanoTime() > 0) {
                throw blocked;
            }
            blocked = null;
            try {
                return send(base, path);
            } catch (Refused e) {
                if (e.needsRest()) {
                    blocked = e;
                    blockedUntil = System.nanoTime() + REST.toNanos();
                }
                throw e;
            }
        }
    }

    private Answer send(URI base, String path) throws IOException, InterruptedException {
        HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30))
                .header("User-Agent", "Genesis " + contact.get()).header("Accept-Encoding", "gzip").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) {
            throw new Refused(r.statusCode());
        }
        byte[] body = r.body();
        boolean packed = r.headers().firstValue("Content-Encoding").orElse("").equals("gzip");
        try (var in = packed ? new GZIPInputStream(new ByteArrayInputStream(body)) : new ByteArrayInputStream(body)) {
            return new Answer(Json.MAPPER.readTree(in), body.length);
        }
    }
}
