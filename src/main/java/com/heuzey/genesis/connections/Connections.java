package com.heuzey.genesis.connections;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.databento.DatabentoStream;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabLogin;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** What the app has to connect with, and what is still missing. One for all windows, with no UI code. */
public final class Connections implements AutoCloseable {

    public enum Light {
        /** Not known yet. */
        UNKNOWN,
        GOOD,
        /** Working on it by itself. */
        BUSY,
        /** The user has to do something. */
        ACTION
    }

    /**
     * @param brief what to do, in a word or two. Empty if nothing
     * @param full  a whole sentence
     */
    public record Line(Light light, String brief, String full) {
    }

    /**
     * A provider's connection as the app uses it.
     *
     * @param state     how it is doing, or null if it was not needed yet
     * @param reconnect connects again after new keys or a new login
     */
    public record Provider(Supplier<FeedEvent.State> state, Runnable reconnect) {
    }

    /** From here on the login could end during the next trading day. */
    private static final Duration REMIND = Duration.ofHours(24);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE, MMM d 'at' h:mm a", Locale.US);

    private final SecretStore secrets;
    private final SchwabAuth auth;
    private final SchwabLogin login;
    private final Provider schwab;
    private final Provider alpaca;
    private final Provider databento;
    private final Provider marketNews;
    private final Provider sec;
    private final Clock clock;
    private final ZoneId zone;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("connections").factory());

    /** Null until the Keychain was read. */
    private volatile Boolean schwabKeys;
    private volatile Boolean alpacaKeys;
    private volatile Boolean databentoKey;
    private volatile Boolean marketNewsKey;
    private volatile Boolean contact;
    private volatile Instant loggedInAt;
    private volatile Instant loginEnds;
    private boolean lookedBefore;

    /**
     * @param auth   null if this session does not use Schwab, like login and schwab
     * @param schwab its reconnect also runs when a new login appears
     * @param databento  null if this session does not use it
     * @param marketNews null if this session has no news, like sec
     */
    public Connections(SecretStore secrets, SchwabAuth auth, SchwabLogin login, Provider schwab, Provider alpaca, Provider databento,
                       Provider marketNews, Provider sec, Clock clock, ZoneId zone) {
        this.secrets = secrets;
        this.auth = auth;
        this.login = login;
        this.schwab = schwab;
        this.alpaca = alpaca;
        this.databento = databento;
        this.marketNews = marketNews;
        this.sec = sec;
        this.clock = clock;
        this.zone = zone;
        reader.execute(this::readKeys);
        // Also finds a login made with ./measure login.
        reader.scheduleWithFixedDelay(this::readLogin, 0, 30, TimeUnit.SECONDS);
    }

    public boolean usesSchwab() {
        return auth != null;
    }

    public boolean usesDatabento() {
        return databento != null;
    }

    public boolean usesNews() {
        return sec != null;
    }

    public Line schwab() {
        if (schwabKeys == null) {
            return new Line(Light.UNKNOWN, "", "Checking");
        }
        if (!schwabKeys) {
            return new Line(Light.ACTION, "add keys", "Add your app key and secret");
        }
        Instant ends = loginEnds;
        if (ends == null) {
            return new Line(Light.ACTION, "log in", "Not logged in");
        }
        Instant now = clock.instant();
        if (!now.isBefore(ends)) {
            return new Line(Light.ACTION, "log in", "The login ended on " + DAY.format(ends.atZone(zone)));
        }
        FeedEvent.State s = schwab.state.get();
        if (s != null && s.status() == FeedEvent.Status.FAILED) {
            return new Line(Light.ACTION, "log in", s.detail());
        }
        if (auth.isRefused()) {
            return new Line(Light.ACTION, "log in", "Schwab ended the login early. Log in again");
        }
        if (s != null && s.status() == FeedEvent.Status.RECONNECTING) {
            return new Line(Light.BUSY, "retrying", "Reconnecting: " + s.detail());
        }
        if (now.isAfter(ends.minus(REMIND))) {
            return new Line(Light.ACTION, "ends " + TIME.format(ends.atZone(zone)),
                    "The login ends on " + DAY.format(ends.atZone(zone)) + ". Log in again to renew it");
        }
        return new Line(Light.GOOD, "", (s != null && s.status() == FeedEvent.Status.LIVE ? "Connected" : "Logged in")
                + ". The login ends on " + DAY.format(ends.atZone(zone)));
    }

    public Line alpaca() {
        return prices(alpaca, alpacaKeys, "add keys", "Add your key ID and secret key", "check keys", databento == null
                ? "Keys stored. Connects when you load a symbol" : "Keys stored. Used for older candles and news");
    }

    public Line databento() {
        return prices(databento, databentoKey, "add key", "Add your key", "check key", "Key stored. Connects when you load a symbol");
    }

    /** One that the trades and quotes come from. */
    private static Line prices(Provider provider, Boolean stored, String add, String addFull, String check, String ready) {
        if (stored == null) {
            return new Line(Light.UNKNOWN, "", "Checking");
        }
        if (!stored) {
            return new Line(Light.ACTION, add, addFull);
        }
        FeedEvent.State s = provider.state.get();
        if (s != null && s.status() == FeedEvent.Status.FAILED) {
            return new Line(Light.ACTION, check, s.detail());
        }
        if (s != null && s.status() == FeedEvent.Status.RECONNECTING) {
            return new Line(Light.BUSY, "retrying", "Reconnecting: " + s.detail());
        }
        return new Line(Light.GOOD, "", s != null && s.status() == FeedEvent.Status.LIVE ? "Connected" : ready);
    }

    public Line marketNews() {
        return extra(marketNews, marketNewsKey, "Not used. Add a key to get press releases", "Key stored");
    }

    public Line sec() {
        return extra(sec, contact, "Not used. Add an email address to list company filings", "Email stored");
    }

    /** The app is complete without it, so a missing key is nothing that has to be done. */
    private static Line extra(Provider provider, Boolean stored, String add, String ready) {
        if (stored == null) {
            return new Line(Light.UNKNOWN, "", "Checking");
        }
        if (!stored) {
            return new Line(Light.UNKNOWN, "", add);
        }
        FeedEvent.State s = provider.state.get();
        if (s != null && s.status() == FeedEvent.Status.FAILED) {
            return new Line(Light.ACTION, "", s.detail());
        }
        if (s != null && s.status() == FeedEvent.Status.RECONNECTING) {
            return new Line(Light.BUSY, "", "Trying again: " + s.detail());
        }
        return new Line(Light.GOOD, "", s != null && s.status() == FeedEvent.Status.LIVE ? "Connected" : ready + ". Connects when you open the news");
    }

    public boolean hasMarketNewsKey() {
        return Boolean.TRUE.equals(marketNewsKey);
    }

    public boolean hasContact() {
        return Boolean.TRUE.equals(contact);
    }

    public boolean hasSchwabKeys() {
        return Boolean.TRUE.equals(schwabKeys);
    }

    public boolean hasAlpacaKeys() {
        return Boolean.TRUE.equals(alpacaKeys);
    }

    /** Waits for the user to finish in the browser, so never call it on the UI thread. */
    public void logIn() throws IOException, InterruptedException {
        login.login();
        run(this::readLogin);
    }

    public void paste(String address) throws IOException {
        login.paste(address);
    }

    public void cancelLogin() {
        if (login != null) {
            login.cancel();
        }
    }

    public boolean hasDatabentoKey() {
        return Boolean.TRUE.equals(databentoKey);
    }

    /** Blank values keep what is stored. Uses the Keychain, so never call it on the UI thread. */
    public void saveSchwabKeys(String key, String secret) throws IOException {
        boolean changed = save(SchwabAuth.APP_KEY, key) | save(SchwabAuth.APP_SECRET, secret);
        if (changed) {
            // A login belongs to the app key it was made with.
            auth.logout();
        }
        run(this::readKeys);
        run(this::readLogin);
    }

    /** As {@link #saveSchwabKeys}. Connects at once, which shows whether the keys are right. */
    public void saveAlpacaKeys(String id, String secret) throws IOException {
        save(AlpacaStream.KEY_ID, id);
        save(AlpacaStream.SECRET, secret);
        run(() -> {
            readKeys();
            if (hasAlpacaKeys()) {
                alpaca.reconnect.run();
            }
        });
    }

    /** Connects at once, which shows whether the key is right. */
    public void saveDatabentoKey(String key) throws IOException {
        save(DatabentoStream.KEY, key);
        run(() -> {
            readKeys();
            databento.reconnect.run();
        });
    }

    /** Connects at once, which shows whether the key is right. */
    public void saveMarketNewsKey(String key) throws IOException {
        save(MarketNewsRest.KEY, key);
        run(() -> {
            readKeys();
            marketNews.reconnect.run();
        });
    }

    /** Asks for the filings at once, which shows whether the SEC takes the address. */
    public void saveContact(String email) throws IOException {
        String address = email == null ? "" : email.strip();
        if (!address.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw new IOException("This is not an email address");
        }
        save(SecRest.CONTACT, address);
        run(() -> {
            readKeys();
            sec.reconnect.run();
        });
    }

    /** Returns true if this replaced or added a value. */
    private boolean save(String name, String value) throws IOException {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || secrets.read(name).equals(Optional.of(v))) {
            return false;
        }
        if (!v.matches("[!-~]+")) {
            throw new IOException("A key has no spaces or special characters in it. Copy it again");
        }
        secrets.write(name, v);
        return true;
    }

    private void run(Runnable task) {
        if (!reader.isShutdown()) {
            reader.execute(task);
        }
    }

    private void readKeys() {
        try {
            if (auth != null) {
                schwabKeys = secrets.has(SchwabAuth.APP_KEY, SchwabAuth.APP_SECRET);
            }
            if (sec != null) {
                contact = secrets.has(SecRest.CONTACT);
                marketNewsKey = secrets.has(MarketNewsRest.KEY);
            }
            if (databento != null) {
                databentoKey = secrets.has(DatabentoStream.KEY);
            }
            alpacaKeys = secrets.has(AlpacaStream.KEY_ID, AlpacaStream.SECRET);
        } catch (IOException | RuntimeException e) {
            // Stays as it was, and unknown at first.
        }
    }

    private void readLogin() {
        if (auth == null) {
            return;
        }
        Instant at = null;
        try {
            var tokens = auth.current();
            at = tokens.loginAt();
            loginEnds = tokens.loginExpires();
        } catch (SchwabAuth.LoginRequired e) {
            loginEnds = null;
        } catch (IOException | RuntimeException e) {
            return;
        }
        boolean isNew = at != null && !at.equals(loggedInAt);
        loggedInAt = at;
        if (isNew && lookedBefore) {
            schwab.reconnect.run();
        }
        lookedBefore = true;
    }

    @Override
    public void close() {
        cancelLogin();
        reader.shutdownNow();
    }
}
