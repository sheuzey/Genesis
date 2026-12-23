package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Instruction;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.schwab.CallbackServer;
import com.heuzey.genesis.schwab.KeychainSecretStore;
import com.heuzey.genesis.schwab.SchwabAccount;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabGateway;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.schwab.SecretStore;
import com.heuzey.genesis.schwab.Tokens;
import tools.jackson.databind.JsonNode;

import java.io.BufferedWriter;
import java.io.Console;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
              preview SYMBOL PRICE
                               Ask Schwab to check 1-share orders at this price. Nothing is ordered
              logout           Delete the stored Schwab login
            """;

    private final SecretStore secrets;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final SchwabAuth auth;
    private final SchwabRest rest;
    private final URI alpaca;
    private final Path root;
    private final URI api;

    MeasureCli(SecretStore secrets, URI schwabApi, URI alpaca, Path root) {
        this.secrets = secrets;
        this.api = schwabApi;
        this.auth = new SchwabAuth(http, schwabApi, secrets, Clock.systemUTC());
        this.rest = new SchwabRest(http, schwabApi, auth);
        this.alpaca = alpaca;
        this.root = root;
    }

    public static void main(String[] args) {
        MeasureCli cli = new MeasureCli(new KeychainSecretStore("Genesis"), SchwabAuth.API, AlpacaStream.BASE, Path.of(""));
        int exit;
        try {
            exit = cli.dispatch(args);
        } catch (Exception e) {
            System.err.println("Error: " + (e instanceof IOException || e instanceof IllegalArgumentException
                    ? e.getMessage() : e.getClass().getSimpleName()));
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
        Map<String, String> names = new java.util.LinkedHashMap<>();
        names.put(SchwabAuth.APP_KEY, "Schwab app key");
        names.put(SchwabAuth.APP_SECRET, "Schwab app secret");
        names.put(AlpacaStream.KEY_ID, "Alpaca key ID");
        names.put(AlpacaStream.SECRET, "Alpaca secret key");
        for (Map.Entry<String, String> e : names.entrySet()) {
            boolean stored = secrets.read(e.getKey()).isPresent();
            char[] typed = console().readPassword("%s%s: ", e.getValue(), stored ? " (stored)" : "");
            String value = typed == null ? "" : new String(typed).strip();
            if (!value.isEmpty()) {
                secrets.write(e.getKey(), value);
                System.out.println("  saved");
            }
        }
    }

    private void login() throws Exception {
        String state = SchwabAuth.newState();
        URI url = auth.authorizeUrl(state);
        Console console = console();
        CompletableFuture<String> code;
        CallbackServer server = null;
        try {
            server = new CallbackServer(URI.create(SchwabAuth.CALLBACK).getPort(), state);
            code = server.code();
        } catch (Exception e) {
            System.out.println("Could not listen for the login answer, so you will need to paste it.");
            code = new CompletableFuture<>();
        }
        try {
            new ProcessBuilder("/usr/bin/open", url.toString()).start();
            System.out.println("""
                    Your browser is opening Schwab's login page.
                    After you approve, the browser warns about the certificate for 127.0.0.1. That is this
                    tool on your own Mac: choose Advanced, then continue.
                    If the page will not load, copy its full address and paste it here (it stays hidden).
                    """);
            CompletableFuture<String> answer = code;
            Thread.ofPlatform().daemon().start(() -> {
                while (!answer.isDone()) {
                    char[] pasted = console.readPassword("Waiting for Schwab, or paste the address: ");
                    if (pasted == null) {
                        return;
                    }
                    try {
                        answer.complete(SchwabAuth.codeFrom(new String(pasted), state));
                    } catch (IOException e) {
                        System.out.println(e.getMessage());
                    }
                }
            });
            Tokens tokens = auth.exchange(answer.get(5, TimeUnit.MINUTES));
            System.out.println("\nLogged in. Log in again before " + local(tokens.loginExpires()) + ".");
        } catch (TimeoutException e) {
            throw new IOException("No login answer after 5 minutes");
        } finally {
            if (server != null) {
                server.close();
            }
        }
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
        System.out.println("Alpaca keys: " + (secrets.read(AlpacaStream.KEY_ID).isPresent()
                && secrets.read(AlpacaStream.SECRET).isPresent() ? "stored (tested when you run a measurement)" : "MISSING"));
    }

    /** Uses only Schwab's preview call, which checks an order without placing it. */
    private void preview(String[] args) throws Exception {
        if (args.length != 3 || !args[2].matches("\\d+(\\.\\d{1,4})?")) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
        String symbol = args[1].toUpperCase(java.util.Locale.ROOT);
        long price = Px.of(new java.math.BigDecimal(args[2]));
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
        if (symbol == null || !symbol.matches("[A-Z][A-Z0-9./]{0,9}") || !(minutes > 0 && minutes <= 480)
                || !only.matches("|schwab|alpaca") || !feed.matches("iex|sip|test")) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
        measure(symbol, Duration.ofMillis((long) (minutes * 60_000)), !only.equals("alpaca"), !only.equals("schwab"), feed);
    }

    /** Measures, then writes the raw messages to local/ and the results to docs/feed-measurements.md. */
    void measure(String symbol, Duration length, boolean useSchwab, boolean useAlpaca, String feed) throws Exception {
        Instant started = Instant.now();
        Measurement m = new Measurement(symbol, started);
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(Report.MARKET).format(started);
        Path capture = root.resolve("local/captures/" + symbol.replaceAll("[^A-Z0-9]", "_") + "-" + stamp + ".jsonl");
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
                subscribe(schwab, "LEVELONE_EQUITIES", symbol, "0,1,2,3,4,5,8,9,34,35,46,47,48,49", m);
                subscribe(schwab, "NYSE_BOOK", symbol, "0,1,2,3", m);
                subscribe(schwab, "NASDAQ_BOOK", symbol, "0,1,2,3", m);
            }
            if (useAlpaca) {
                m.expectAlpaca(feed);
                alpacaStream = AlpacaStream.connect(http, alpaca, feed, stored(AlpacaStream.KEY_ID),
                        stored(AlpacaStream.SECRET), new AlpacaStream.Listener() {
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

    private String stored(String name) throws IOException {
        return secrets.read(name).orElseThrow(() -> new IOException("No '" + name + "' stored. Run: ./measure keys"));
    }

    private static Console console() throws IOException {
        Console console = System.console();
        if (console == null) {
            throw new IOException("Run this in a terminal window, so typing can stay hidden");
        }
        return console;
    }

    private static String local(Instant t) {
        return DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US).withZone(java.time.ZoneId.systemDefault()).format(t);
    }
}
