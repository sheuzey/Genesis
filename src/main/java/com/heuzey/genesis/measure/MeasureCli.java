package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaNews;
import com.heuzey.genesis.alpaca.AlpacaPrices;
import com.heuzey.genesis.alpaca.AlpacaRest;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.marketnews.MarketNews;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.marketnews.MarketNewsStream;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Instruction;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.schwab.SchwabAccount;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabGateway;
import com.heuzey.genesis.schwab.SchwabLogin;
import com.heuzey.genesis.schwab.SchwabNews;
import com.heuzey.genesis.schwab.SchwabPrices;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.sec.SecNews;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.KeychainSecretStore;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.BufferedWriter;
import java.io.Console;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Console tool for milestone 1. It only reads: nothing here can place an order. */
public final class MeasureCli {

    private static final String USAGE = """
            Usage: ./measure <command>

              keys             Store the Schwab and Alpaca keys in the macOS Keychain
              login            Log in to Schwab in the browser (needed about every 7 days)
              check            Test the login, account access, market hours and stream address
              run SYMBOL       Measure every feed for one symbol
                --minutes N    How long to measure (default 10)
                --only NAME    Just one provider: schwab or alpaca
                --alpaca FEED  iex (default), sip or test
              news SYMBOL      List what each source of news has for one symbol
              speed            Compare how fast new press releases and articles arrive. Close Genesis first
                --minutes N    How long to listen (default 5)
              preview SYMBOL PRICE
                               Ask Schwab to check 1-share orders at this price. Nothing is ordered
              logout           Delete the stored Schwab login
            """;

    private static final String SYMBOL = "[A-Z][A-Z0-9./]{0,9}";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(FeedInfo.MARKET);

    private final SecretStore secrets;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final SchwabAuth auth;
    private final SchwabRest rest;
    private final URI alpaca;
    private final AlpacaRest archive;
    private final MarketNewsRest releases;
    private final URI releaseStream;
    private final SecRest filings;
    private final Path root;
    private final URI api;

    MeasureCli(SecretStore secrets, URI schwabApi, URI alpaca, URI alpacaData, MarketNewsRest releases, URI releaseStream, SecRest filings, Path root) {
        this.secrets = secrets;
        this.api = schwabApi;
        this.auth = new SchwabAuth(http, schwabApi, secrets, Clock.systemUTC());
        this.rest = new SchwabRest(http, schwabApi, auth);
        this.alpaca = alpaca;
        this.archive = new AlpacaRest(http, alpacaData, secrets);
        this.releases = releases;
        this.releaseStream = releaseStream;
        this.filings = filings;
        this.root = root;
    }

    public static void main(String[] args) {
        SecretStore secrets = new KeychainSecretStore();
        HttpClient web = HttpClient.newHttpClient();
        MeasureCli cli = new MeasureCli(secrets, SchwabAuth.API, AlpacaStream.BASE, AlpacaRest.BASE,
                new MarketNewsRest(web, MarketNewsRest.BASE, secrets), MarketNewsStream.ADDRESS, new SecRest(web, SecRest.DATA, SecRest.SITE, secrets), Path.of(""));
        int exit;
        try {
            exit = cli.dispatch(args);
        } catch (Exception e) {
            System.err.println("Error: " + (e instanceof IOException || e instanceof IllegalArgumentException
                    ? e.getMessage() : e.getClass().getSimpleName())
                    + (e instanceof SchwabAuth.LoginRequired ? ". Run: ./measure login"
                    : e instanceof SecretStore.Missing ? ". Run: ./measure keys" : ""));
            exit = 1;
        }
        System.exit(exit);
    }

    int dispatch(String[] args) throws Exception {
        switch (args.length == 0 ? "" : args[0]) {
            case "keys" -> keys();
            case "login" -> login();
            case "check" -> check();
            case "run" -> run(args);
            case "news" -> news(args, Duration.ofSeconds(15));
            case "speed" -> {
                if (args.length != 1 && !(args.length == 3 && args[1].equals("--minutes") && args[2].matches("[0-9]{1,3}"))) {
                    throw new IllegalArgumentException("Check the options.\n" + USAGE);
                }
                speed(Duration.ofMinutes(args.length == 1 ? 5 : Integer.parseInt(args[2])));
            }
            case "preview" -> preview(args);
            case "logout" -> {
                auth.logout();
                System.out.println("Schwab login deleted. Your keys are still stored.");
            }
            default -> {
                System.out.print(USAGE);
                return args.length == 0 ? 0 : 2;
            }
        }
        return 0;
    }

    private void keys() throws IOException {
        System.out.println("Typing stays hidden. Press Return to keep a stored value.");
        Map<String, String> names = new LinkedHashMap<>();
        names.put(SchwabAuth.APP_KEY, "Schwab app key");
        names.put(SchwabAuth.APP_SECRET, "Schwab app secret");
        names.put(AlpacaStream.KEY_ID, "Alpaca key ID");
        names.put(AlpacaStream.SECRET, "Alpaca secret key");
        names.put(MarketNewsRest.KEY, "MarketNewsAPI key, if you use it");
        for (Map.Entry<String, String> e : names.entrySet()) {
            boolean stored = secrets.has(e.getKey());
            char[] typed = console().readPassword("%s%s: ", e.getValue(), stored ? " (stored)" : "");
            String value = typed == null ? "" : new String(typed).strip();
            if (!value.isEmpty()) {
                secrets.write(e.getKey(), value);
                System.out.println("  saved");
            }
        }
    }

    private void login() throws Exception {
        Console console = console();
        SchwabLogin login = new SchwabLogin(auth, page -> new ProcessBuilder("/usr/bin/open", page.toString()).start());
        System.out.println("""
                Your browser is opening Schwab's login page.
                After you approve, the browser warns about the certificate for 127.0.0.1. That is this
                tool on your own Mac: choose Advanced, then continue.
                If the page will not load, copy its full address and paste it here (it stays hidden).
                """);
        Thread.ofPlatform().daemon().start(() -> {
            while (true) {
                char[] pasted = console.readPassword("Waiting for Schwab, or paste the address: ");
                if (pasted == null) {
                    return;
                }
                try {
                    login.paste(new String(pasted));
                    return;
                } catch (IOException e) {
                    System.out.println(e.getMessage());
                }
            }
        });
        System.out.println("\nLogged in. Log in again before " + local(login.login().loginExpires()) + ".");
    }

    private void check() throws Exception {
        auth.accessToken();
        System.out.println("Schwab login: OK, valid until " + local(auth.current().loginExpires()));
        System.out.println("Accounts visible: " + rest.accountNumbers().size());
        String stream = rest.userPreference().path("streamerInfo").path(0).path("streamerSocketUrl").asString("");
        System.out.println("Stream address: " + (stream.isEmpty() ? "MISSING" : "OK"));
        Measurement hours = new Measurement("", Instant.now());
        readHours(rest.equityHours(), hours);
        System.out.println("Session times: " + (hours.sessionHours.isEmpty() ? "none returned, market may be closed today"
                : String.join("; ", hours.sessionHours)));
        SchwabPrices prices = new SchwabPrices(rest, new AlpacaPrices(archive));
        List<Bar> days = prices.days("SPY");
        System.out.println("Daily prices: " + (days.isEmpty() ? "MISSING" : "OK, " + days.size() + " days from " + day(days.getFirst()) + " to " + day(days.getLast())));
        List<Bar> minutes = prices.minutes("SPY", 1, Instant.now().minus(Duration.ofDays(5)));
        System.out.println("One-minute prices: " + (minutes.isEmpty() ? "MISSING"
                : "OK, newest from " + local(Instant.ofEpochSecond(minutes.getLast().time())) + ", now " + local(Instant.now())));
        System.out.println("Alpaca keys: " + (secrets.has(AlpacaStream.KEY_ID, AlpacaStream.SECRET)
                ? "stored (tested when you run a measurement)" : "MISSING"));
        try {
            // Where it begins, and whether the candles before the ones from Schwab are there.
            for (Instant before : List.of(Instant.now().minus(Duration.ofDays(5)), Instant.parse("2016-02-01T00:00:00Z"))) {
                List<Bar> older = prices.older().older("SPY", 1, before);
                System.out.println("Older one-minute prices: " + (older.isEmpty() ? "MISSING before " + before
                        : "OK, " + older.size() + " from " + day(older.getFirst()) + " to " + day(older.getLast())));
            }
        } catch (IOException e) {
            System.out.println("Older one-minute prices: " + e.getMessage());
        }
    }

    private static LocalDate day(Bar bar) {
        return Instant.ofEpochSecond(bar.time()).atZone(FeedInfo.MARKET).toLocalDate();
    }

    /** Uses only Schwab's preview call, which checks an order without placing it. */
    private void preview(String[] args) throws Exception {
        if (args.length != 3 || !args[2].matches("\\d+(\\.\\d{1,4})?")) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
        String symbol = args[1].toUpperCase(Locale.ROOT);
        long price = Px.of(new BigDecimal(args[2]));
        SchwabGateway schwab = new SchwabGateway(http, api, auth, rest, new SchwabAccount(rest));
        System.out.println("Preview only: nothing is ordered. Without a matching position, SELL and BUY_TO_COVER may be refused.");
        for (Hours hours : Hours.values()) {
            for (Instruction instruction : Instruction.values()) {
                for (OrderRequest.Type type : OrderRequest.Type.values()) {
                    if (type != OrderRequest.Type.LIMIT && (hours == Hours.EXT || instruction != Instruction.BUY)) {
                        continue;
                    }
                    SchwabGateway.Preview p = schwab.preview(new OrderRequest(symbol, instruction, type,
                            type == OrderRequest.Type.MARKET ? 0 : price, 1, hours));
                    System.out.println((p.accepted() ? "OK      " : "REFUSED ") + instruction + " " + type + " " + hours
                            + (p.messages().isEmpty() ? "" : "\n          " + String.join("\n          ", p.messages())));
                }
            }
        }
    }

    /** What the sources have. Schwab's docs do not mention its news feed, so this shows whether it works and what is in it. */
    void news(String[] args, Duration wait) throws Exception {
        String symbol = args.length == 2 ? args[1].toUpperCase(Locale.ROOT) : "";
        if (!symbol.matches(SYMBOL)) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
        try (AlpacaNews articles = new AlpacaNews(archive)) {
            System.out.println(NewsReport.of("Alpaca's newest page for " + symbol, articles.newest(symbol).headlines()));
        } catch (IOException e) {
            System.out.println("No news from Alpaca: " + e.getMessage() + "\n");
        }
        try (MarketNews market = new MarketNews(http, releaseStream, releases)) {
            System.out.println(NewsReport.of("MarketNewsAPI's newest page for " + symbol, market.newest(symbol)));
        } catch (IOException e) {
            System.out.println("No news from MarketNewsAPI: " + e.getMessage() + "\n");
        }
        try (SecNews sec = new SecNews(filings)) {
            System.out.println(NewsReport.of("The SEC's newest filings for " + symbol, sec.newest(symbol)));
        } catch (IOException e) {
            System.out.println("No filings from the SEC: " + e.getMessage() + "\n");
        }
        // Genesis asks for a second symbol with another command, so that is tried as well.
        String second = symbol.equals("AAPL") ? "MSFT" : "AAPL";
        Map<String, List<JsonNode>> received = new ConcurrentHashMap<>();
        Path capture = root.resolve("local/captures/NEWS-" + symbol.replaceAll("[^A-Z0-9]", "_") + "-" + STAMP.format(Instant.now()) + ".jsonl");
        Files.createDirectories(capture.getParent());
        SchwabStream stream = SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), new SchwabStream.Listener() {
            @Override
            public void onData(String service, JsonNode content, Arrival at) {
                received.computeIfAbsent(content.path("key").asString("?"), k -> new CopyOnWriteArrayList<>()).add(content);
            }

            @Override
            public void onLost(String reason) {
                System.out.println("Connection lost: " + reason);
            }
        });
        try {
            for (String s : List.of(symbol, second)) {
                try {
                    stream.subscribe(SchwabNews.SERVICE, s, SchwabNews.FIELDS);
                    System.out.println("Schwab accepted the request for " + s + ". Listening for " + wait.toSeconds() + " seconds.");
                    Thread.sleep(wait);
                } catch (IOException e) {
                    System.out.println("No news for " + s + ": " + e.getMessage());
                }
            }
        } finally {
            stream.close();
        }
        List<String> raw = new ArrayList<>();
        for (String s : List.of(symbol, second)) {
            List<JsonNode> all = received.getOrDefault(s, List.of());
            all.forEach(c -> raw.add(c.toString()));
            System.out.println("\n" + NewsReport.ofMessages("Schwab's feed for " + s, all));
        }
        Files.write(capture, raw);
        System.out.println("Raw messages: " + capture);
    }

    /** All press releases from MarketNewsAPI beside all of Alpaca's articles, as they arrive. */
    String speed(Duration length) throws Exception {
        System.out.println(clockOffset());
        NewsSpeed speed = new NewsSpeed(Instant.now());
        List<KeptConnection.Stream> streams = new ArrayList<>();
        try {
            try {
                MarketNewsStream market = MarketNewsStream.connect(http, releaseStream, releases, new MarketNewsStream.Listener() {
                    @Override
                    public void onArticle(JsonNode article, Arrival at) {
                        show(speed, "MarketNewsAPI", MarketNews.headline(article), at);
                    }

                    @Override
                    public void onDailyLimit() {
                        System.out.println("MarketNewsAPI's messages for today are used up.");
                    }

                    @Override
                    public void onLost(String reason) {
                        System.out.println("MarketNewsAPI connection lost: " + reason);
                    }
                });
                streams.add(market);
                speed.expect("MarketNewsAPI");
                market.subscribe(MarketNewsStream.RELEASES);
            } catch (IOException e) {
                System.out.println("Not listening to MarketNewsAPI: " + e.getMessage());
            }
            try {
                AlpacaStream articles = AlpacaStream.news(http, alpaca, secrets, new AlpacaStream.Listener() {
                    @Override
                    public void onData(String type, JsonNode message, Arrival at) {
                        if (type.equals("n")) {
                            show(speed, "Alpaca", AlpacaNews.headline(message), at);
                        }
                    }

                    @Override
                    public void onLost(String reason) {
                        System.out.println("Alpaca connection lost: " + reason);
                    }
                });
                streams.add(articles);
                speed.expect("Alpaca");
                articles.subscribe("*");
            } catch (IOException e) {
                System.out.println("Not listening to Alpaca's news: " + e.getMessage());
            }
            if (streams.isEmpty()) {
                return "";
            }
            System.out.println("Listening for " + (length.toMinutes() > 0 ? length.toMinutes() + " minutes" : length.toSeconds() + " seconds") + ".");
            Thread.sleep(length);
        } finally {
            streams.forEach(KeptConnection.Stream::close);
        }
        System.out.println("\n" + speed.report());
        return speed.report();
    }

    private static void show(NewsSpeed speed, String source, Headline h, Arrival at) {
        String line = h == null ? null : speed.add(source, h, at.wall());
        if (line != null) {
            System.out.println(line);
        }
    }

    private void run(String[] args) throws Exception {
        String symbol = null;
        double minutes = 10;
        String only = "";
        String feed = "iex";
        for (int i = 1; i < args.length; i++) {
            if (args[i].startsWith("--") && i + 1 == args.length) {
                throw new IllegalArgumentException(args[i] + " needs a value");
            }
            switch (args[i]) {
                case "--minutes" -> minutes = Double.parseDouble(args[++i]);
                case "--only" -> only = args[++i];
                case "--alpaca" -> feed = args[++i];
                default -> symbol = args[i].toUpperCase(Locale.ROOT);
            }
        }
        if (symbol == null || !symbol.matches(SYMBOL) || !(minutes > 0 && minutes <= 480)
                || !only.matches("|schwab|alpaca") || !feed.matches("iex|sip|test")) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
        measure(symbol, Duration.ofMillis((long) (minutes * 60_000)), !only.equals("alpaca"), !only.equals("schwab"), feed);
    }

    /** Measures, then writes the raw messages to local/ and the results to docs/feed-measurements.md. */
    void measure(String symbol, Duration length, boolean useSchwab, boolean useAlpaca, String feed) throws Exception {
        Instant started = Instant.now();
        Measurement m = new Measurement(symbol, started);
        Path capture = root.resolve("local/captures/" + symbol.replaceAll("[^A-Z0-9]", "_") + "-" + STAMP.format(started) + ".jsonl");
        Files.createDirectories(capture.getParent());
        CountDownLatch stop = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(1);
        Thread onInterrupt = new Thread(() -> {
            stop.countDown();
            try {
                written.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Runtime.getRuntime().addShutdownHook(onInterrupt);

        SchwabStream schwab = null;
        AlpacaStream alpacaStream = null;
        try (BufferedWriter raw = Files.newBufferedWriter(capture)) {
            m.note(clockOffset());
            if (useSchwab) {
                m.expectSchwab();
                readHours(rest.equityHours(), m);
                schwab = SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), new SchwabStream.Listener() {
                    @Override
                    public void onData(String service, JsonNode content, Arrival at) {
                        m.schwab(service, content, at);
                        write(raw, service, content, at, m);
                    }

                    @Override
                    public void onLost(String reason) {
                        lost("Schwab", reason, m, stop);
                    }
                });
                subscribe(schwab, "LEVELONE_EQUITIES", symbol, "0,1,2,3,4,5,8,9,11,12,34,35,46,47,48,49", m);
                subscribe(schwab, "NYSE_BOOK", symbol, "0,1,2,3", m);
                subscribe(schwab, "NASDAQ_BOOK", symbol, "0,1,2,3", m);
                subscribe(schwab, "CHART_EQUITY", symbol, "0,1,2,3,4,5,6,7,8", m);
            }
            if (useAlpaca) {
                m.expectAlpaca(feed);
                alpacaStream = AlpacaStream.connect(http, alpaca, feed, secrets, new AlpacaStream.Listener() {
                            @Override
                            public void onData(String type, JsonNode message, Arrival at) {
                                m.alpaca(type, message, at);
                                write(raw, "ALPACA", message, at, m);
                            }

                            @Override
                            public void onLost(String reason) {
                                lost("Alpaca", reason, m, stop);
                            }
                        });
                alpacaStream.subscribe(symbol);
            }

            System.out.println("Measuring " + symbol + ". Press Ctrl-C to stop early and keep the results.");
            long begin = System.nanoTime();
            long end = begin + length.toNanos();
            while (System.nanoTime() < end
                    && !stop.await(Math.min(30_000_000_000L, end - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                System.out.println("  " + Duration.ofNanos(System.nanoTime() - begin).toSeconds() + "s  " + m.counts());
            }
            Duration elapsed = Duration.ofNanos(System.nanoTime() - begin);
            if (elapsed.compareTo(length) < 0) {
                m.note("Stopped early, before the planned " + length.toSeconds() + " seconds.");
            }
            if (schwab != null) {
                m.note("Longest silence on the Schwab connection, heartbeats included: " + schwab.longestSilence().toSeconds() + " s.");
            }
            if (alpacaStream != null) {
                m.note("Longest silence on the Alpaca connection, pings included: " + alpacaStream.longestSilence().toSeconds() + " s.");
            }
            String report = m.report(elapsed);
            Path results = root.resolve("docs/feed-measurements.md");
            Files.createDirectories(results.getParent());
            Files.writeString(results, report, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            System.out.println(report);
            System.out.println("Added to " + results + ". Raw messages: " + capture);
        } finally {
            if (schwab != null) {
                schwab.close();
            }
            if (alpacaStream != null) {
                alpacaStream.close();
            }
            written.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(onInterrupt);
            } catch (IllegalStateException e) {
                // Already shutting down.
            }
        }
    }

    private static void subscribe(SchwabStream stream, String service, String symbol, String fields, Measurement m)
            throws InterruptedException {
        try {
            stream.subscribe(service, symbol, fields);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            m.note("**" + e.getMessage() + "**");
            System.out.println(e.getMessage());
        }
    }

    private static void lost(String provider, String reason, Measurement m, CountDownLatch stop) {
        m.note("**" + provider + " connection lost: " + reason + ".** Treat this run as incomplete.");
        stop.countDown();
    }

    private static void write(BufferedWriter raw, String source, JsonNode message, Arrival at, Measurement m) {
        String line = Json.MAPPER.createObjectNode().put("at", at.wall().toString()).put("nanos", at.nanos())
                .put("source", source).set("message", message).toString();
        try {
            synchronized (raw) {
                raw.write(line);
                raw.newLine();
            }
        } catch (IOException e) {
            m.note("Raw capture is incomplete: writing failed.");
        }
    }

    /** Walks Schwab's market hours answer: product, then sessionHours, then a list of start and end times. */
    static void readHours(JsonNode answer, Measurement m) {
        for (JsonNode product : answer.path("equity")) {
            product.path("sessionHours").properties().forEach(session -> {
                for (JsonNode span : session.getValue()) {
                    m.sessionHours.add(session.getKey() + " " + span.path("start").asString("?") + " to " + span.path("end").asString("?"));
                }
            });
        }
    }

    /** Delay compares two clocks, so the report says how far this Mac's clock is off. */
    private static String clockOffset() throws InterruptedException {
        try {
            Process p = new ProcessBuilder("/usr/bin/sntp", "time.apple.com").redirectErrorStream(true).start();
            if (p.waitFor(6, TimeUnit.SECONDS)) {
                Matcher found = Pattern.compile("([+-]\\d+\\.\\d+) \\+/- (\\d+\\.\\d+)")
                        .matcher(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                if (found.find()) {
                    return String.format(Locale.US, "Clock check: Apple's time is %+.1f ms from this Mac's, give or take %.1f ms. "
                            + "Add this to the delays to correct them.",
                            Double.parseDouble(found.group(1)) * 1000, Double.parseDouble(found.group(2)) * 1000);
                }
            } else {
                p.destroy();
            }
        } catch (IOException e) {
            // Reported below.
        }
        return "Clock check failed, so delays may include an unknown clock error.";
    }

    private static Console console() throws IOException {
        Console console = System.console();
        if (console == null) {
            throw new IOException("Run this in a terminal window, so typing can stay hidden");
        }
        return console;
    }

    private static String local(Instant t) {
        return DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US).withZone(ZoneId.systemDefault()).format(t);
    }
}
