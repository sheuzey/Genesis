package com.heuzey.genesis.connections;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.massive.MassiveRest;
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
    private final Provider marketNews;
    private final Provider sec;
    private final Provider massive;
    private final Clock clock;
    private final ZoneId zone;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("connections").factory());

    /** Null until the Keychain was read. */
    private volatile Boolean schwabKeys;
    private volatile Boolean alpacaKeys;
    private volatile Boolean marketNewsKey;
    private volatile Boolean contact;
    private volatile Boolean massiveKey;
    private volatile Instant loggedInAt;
    private volatile Instant loginEnds;
    /** False until somebody looked for a login. The keys are there earlier. */
    private volatile boolean loginRead;
    private boolean lookedBefore;

    /**
     * @param auth   null if this session does not use Schwab, like login and schwab
     * @param schwab its reconnect also runs when a new login appears
     * @param marketNews null if this session has no news, like sec and massive
     */
    public Connections(SecretStore secrets, SchwabAuth auth, SchwabLogin login, Provider schwab, Provider alpaca,
                       Provider marketNews, Provider sec, Provider massive, Clock clock, ZoneId zone) {
        this.secrets = secrets;
        this.auth = auth;
        this.login = login;
        this.schwab = schwab;
        this.alpaca = alpaca;
        this.marketNews = marketNews;
        this.sec = sec;
        this.massive = massive;
        this.clock = clock;
        this.zone = zone;
        reader.execute(this::readKeys);
        // Also finds a login made with ./measure login.
        reader.scheduleWithFixedDelay(this::readLogin, 0, 30, TimeUnit.SECONDS);
    }

    public boolean usesSchwab() {
        return auth != null;
    }

    /** Whether it uses the services that the user can do without. */
    public boolean usesExtras() {
        return sec != null;
    }

    public Line schwab() {
        if (schwabKeys == null) {
            return new Line(Light.UNKNOWN, "", "Checking");
        }
        if (!schwabKeys) {
            return new Line(Light.ACTION, "add keys", "Add your app key and secret");
        }
        if (!loginRead) {
            return new Line(Light.UNKNOWN, "", "Checking");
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
        if (alpacaKeys == null) {
            return new Line(Light.UNKNOWN, "", "Checking");
        }
        if (!alpacaKeys) {
            return new Line(Light.ACTION, "add keys", "Add your key ID and secret key");
        }
        FeedEvent.State s = alpaca.state.get();
        if (s != null && s.status() == FeedEvent.Status.FAILED) {
            return new Line(Light.ACTION, "check keys", s.detail());
        }
        if (s != null && s.status() == FeedEvent.Status.RECONNECTING) {
            return new Line(Light.BUSY, "retrying", "Reconnecting: " + s.detail());
        }
        return new Line(Light.GOOD, "", s != null && s.status() == FeedEvent.Status.LIVE ? "Connected" : "Keys stored. Connects when you load a symbol");
    }

    public Line marketNews() {
        return extra(marketNews, marketNewsKey, "Not used. Add a key to get press releases", "Key stored. Connects when you open the news");
    }

    public Line sec() {
        return extra(sec, contact, "Not used. Add an email address to list company filings and signs of dilution", "Email stored");
    }

    public Line massive() {
        return extra(massive, massiveKey, "Not used. Add a key to see the float and the short interest", "Key stored");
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
        return new Line(Light.GOOD, "", s != null && s.status() == FeedEvent.Status.LIVE ? "Connected" : ready);
    }

    public boolean hasMarketNewsKey() {
        return Boolean.TRUE.equals(marketNewsKey);
    }

    public boolean hasMassiveKey() {
        return Boolean.TRUE.equals(massiveKey);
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
    public void saveMarketNewsKey(String key) throws IOException {
        save(MarketNewsRest.KEY, key);
        run(() -> {
            readKeys();
            marketNews.reconnect.run();
        });
    }

    /** As {@link #saveMarketNewsKey}. */
    public void saveMassiveKey(String key) throws IOException {
        save(MassiveRest.KEY, key);
        run(() -> {
            readKeys();
            massive.reconnect.run();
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
                massiveKey = secrets.has(MassiveRest.KEY);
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
        } finally {
            loginRead = true;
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
