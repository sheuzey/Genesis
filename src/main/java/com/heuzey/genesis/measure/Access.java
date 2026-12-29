package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaRest;
import com.heuzey.genesis.databento.DatabentoRest;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;

/**
 * What the commands read from, and where their results go.
 *
 * @param schwab        Schwab's address
 * @param alpaca        Alpaca's streams
 * @param archive       Alpaca's older candles and news
 * @param releases      MarketNewsAPI's archive
 * @param releaseStream MarketNewsAPI's stream
 * @param databento     Databento's data from the past
 * @param root          the folder of the project
 */
record Access(HttpClient http, SecretStore secrets, URI schwab, SchwabAuth auth, SchwabRest rest, URI alpaca, AlpacaRest archive,
              MarketNewsRest releases, URI releaseStream, SecRest filings, DatabentoRest databento, Path root) {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(FeedInfo.MARKET);

    static Access of(HttpClient http, SecretStore secrets, URI schwab, URI alpaca, URI alpacaData, URI releaseData, URI releaseStream,
                     URI secData, URI secSite, URI databento, Path root) {
        SchwabAuth auth = new SchwabAuth(http, schwab, secrets, Clock.systemUTC());
        return new Access(http, secrets, schwab, auth, new SchwabRest(http, schwab, auth), alpaca, new AlpacaRest(http, alpacaData, secrets),
                new MarketNewsRest(http, releaseData, secrets), releaseStream, new SecRest(http, secData, secSite, secrets),
                new DatabentoRest(http, databento, secrets), root);
    }

    SchwabStream schwabStream(SchwabStream.Listener listener) throws Exception {
        return SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener);
    }

    /** Where to keep the raw messages. Git ignores the folder. */
    Path capture(String prefix, String symbol, Instant at) throws IOException {
        return captures(prefix, symbol, at, ".jsonl");
    }

    /** @param end of the name, or empty if several files begin with this one */
    Path captures(String prefix, String symbol, Instant at, String end) throws IOException {
        Path file = root.resolve("local/captures/" + prefix + symbol.replaceAll("[^A-Z0-9]", "_") + "-" + STAMP.format(at) + end);
        Files.createDirectories(file.getParent());
        return file;
    }
}
