package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaPrices;
import com.heuzey.genesis.alpaca.AlpacaRest;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.databento.DatabentoRest;
import com.heuzey.genesis.databento.DatabentoStream;
import com.heuzey.genesis.databento.HistoryCheck;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.marketnews.MarketNewsStream;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Instruction;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.schwab.SchwabAccount;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabGateway;
import com.heuzey.genesis.schwab.SchwabLogin;
import com.heuzey.genesis.schwab.SchwabPrices;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.KeychainSecretStore;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.Console;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The console tool. It only reads: nothing here can place an order. */
public final class MeasureCli {

    private static final String USAGE = """
            Usage: ./measure <command>

              keys             Store the keys for Schwab, Alpaca, Databento and MarketNewsAPI in the macOS Keychain
              login            Log in to Schwab in the browser (needed about every 7 days)
              check            Test the login, account access, market hours and stream address
              run SYMBOL       Measure every feed for one symbol
                --minutes N    How long to measure (default 10)
                --only NAME    Just one provider: schwab or alpaca
                --alpaca FEED  sip (default), iex or test
              news SYMBOL      List what each source of news has for one symbol
              speed            Compare how fast new press releases and articles arrive. Close Genesis first
                --minutes N    How long to listen (default 5)
              halts            Check whether Alpaca sends halts, for all stocks. Close Genesis first
                --minutes N    How long to listen (default 10)
                --alpaca FEED  sip (default) or iex
              preview SYMBOL PRICE
                               Ask Schwab to check 1-share orders at this price. Nothing is ordered
              databento SYMBOL [2026-12-28T13:47]
                               Check one past minute from Databento, New York time. Shows the cost and asks first
              logout           Delete the stored Schwab login
            """;

    private static final String SYMBOL = "[A-Z][A-Z0-9./]{0,9}";

    private final Access to;

    MeasureCli(Access to) {
        this.to = to;
    }

    public static void main(String[] args) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        MeasureCli cli = new MeasureCli(Access.of(http, new KeychainSecretStore(), SchwabAuth.API, AlpacaStream.BASE, AlpacaRest.BASE,
                MarketNewsRest.BASE, MarketNewsStream.ADDRESS, SecRest.DATA, SecRest.SITE, DatabentoRest.BASE, Path.of("")));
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
            case "news" -> news(args);
            case "speed" -> speed(args);
            case "halts" -> halts(args);
            case "preview" -> preview(args);
            case "databento" -> databento(args);
            case "logout" -> {
                to.auth().logout();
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
        names.put(DatabentoStream.KEY, "Databento key, if you use it");
        names.put(MarketNewsRest.KEY, "MarketNewsAPI key, if you use it");
        for (Map.Entry<String, String> e : names.entrySet()) {
            boolean stored = to.secrets().has(e.getKey());
            char[] typed = console().readPassword("%s%s: ", e.getValue(), stored ? " (stored)" : "");
            String value = typed == null ? "" : new String(typed).strip();
            if (!value.isEmpty()) {
                to.secrets().write(e.getKey(), value);
                System.out.println("  saved");
            }
        }
    }

    private void login() throws Exception {
        Console console = console();
        SchwabLogin login = new SchwabLogin(to.auth(), page -> new ProcessBuilder("/usr/bin/open", page.toString()).start());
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
        to.auth().accessToken();
        System.out.println("Schwab login: OK, valid until " + local(to.auth().current().loginExpires()));
        System.out.println("Accounts visible: " + to.rest().accountNumbers().size());
        String stream = to.rest().userPreference().path("streamerInfo").path(0).path("streamerSocketUrl").asString("");
        System.out.println("Stream address: " + (stream.isEmpty() ? "MISSING" : "OK"));
        List<String> hours = FeedRun.hours(to.rest().equityHours());
        System.out.println("Session times: " + (hours.isEmpty() ? "none returned, market may be closed today" : String.join("; ", hours)));
        SchwabPrices prices = new SchwabPrices(to.rest(), new AlpacaPrices(to.archive()));
        List<Bar> days = prices.days("SPY");
        System.out.println("Daily prices: " + (days.isEmpty() ? "MISSING" : "OK, " + days.size() + " days from " + day(days.getFirst()) + " to " + day(days.getLast())));
        List<Bar> minutes = prices.minutes("SPY", 1, Instant.now().minus(Duration.ofDays(5)));
        System.out.println("One-minute prices: " + (minutes.isEmpty() ? "MISSING"
                : "OK, newest from " + local(Instant.ofEpochSecond(minutes.getLast().time())) + ", now " + local(Instant.now())));
        System.out.println("Alpaca keys: " + (to.secrets().has(AlpacaStream.KEY_ID, AlpacaStream.SECRET)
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
        check(args.length == 3 && args[2].matches("\\d+(\\.\\d{1,4})?"));
        String symbol = args[1].toUpperCase(Locale.ROOT);
        long price = Px.of(new BigDecimal(args[2]));
        SchwabGateway schwab = new SchwabGateway(to.http(), to.schwab(), to.auth(), to.rest(), new SchwabAccount(to.rest()));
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

    private void news(String[] args) throws Exception {
        String symbol = args.length == 2 ? args[1].toUpperCase(Locale.ROOT) : "";
        check(symbol.matches(SYMBOL));
        new NewsCheck(to).list(symbol, Duration.ofSeconds(15));
    }

    private void speed(String[] args) throws Exception {
        check(args.length == 1 || args.length == 3 && args[1].equals("--minutes") && args[2].matches("[0-9]{1,3}"));
        new NewsCheck(to).speed(Duration.ofMinutes(args.length == 1 ? 5 : Integer.parseInt(args[2])));
    }

    private void halts(String[] args) throws Exception {
        int minutes = 10;
        String feed = AlpacaStream.ALL_EXCHANGES;
        for (int i = 1; i < args.length; i += 2) {
            String value = i + 1 < args.length ? args[i + 1] : "";
            check(args[i].equals("--minutes") && value.matches("[1-9][0-9]{0,2}") || args[i].equals("--alpaca") && value.matches("iex|sip"));
            if (args[i].equals("--minutes")) {
                minutes = Integer.parseInt(value);
            } else {
                feed = value;
            }
        }
        new HaltCheck(to).listen(feed, Duration.ofMinutes(minutes));
    }

    /** Uses the credit of the Databento account, so it asks first. */
    private void databento(String[] args) throws Exception {
        String symbol = args.length == 2 || args.length == 3 ? args[1].toUpperCase(Locale.ROOT) : "";
        check(symbol.matches(SYMBOL) && (args.length == 2 || args[2].matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}")));
        HistoryCheck check = args.length == 2 ? HistoryCheck.newest(to.databento(), symbol, Instant.now())
                : new HistoryCheck(to.databento(), symbol, LocalDateTime.parse(args[2]).atZone(FeedInfo.MARKET).toInstant());
        System.out.println(check.title());
        String cost = "$" + check.cost().setScale(2, RoundingMode.UP);
        String answer = console().readLine("This takes about %s from your Databento credit. Download it? (y/n) ", cost);
        if (answer == null || !answer.strip().equalsIgnoreCase("y")) {
            System.out.println("Nothing was downloaded.");
            return;
        }
        Path name = to.captures("DATABENTO-", symbol, check.start(), "");
        for (int i = 2; Files.exists(name.resolveSibling(name.getFileName() + "-trades.dbn")); i++) {
            name = to.captures("DATABENTO-", symbol, check.start(), "-" + i);
        }
        System.out.println("\n" + check.run(name));
        System.out.println("Saved: " + name + "-*.dbn");
    }

    private static void check(boolean options) {
        if (!options) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
    }

    private void run(String[] args) throws Exception {
        String symbol = null;
        double minutes = 10;
        String only = "";
        String feed = AlpacaStream.ALL_EXCHANGES;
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
        check(symbol != null && symbol.matches(SYMBOL) && minutes > 0 && minutes <= 480
                && only.matches("|schwab|alpaca") && feed.matches("iex|sip|test"));
        new FeedRun(to, symbol, Duration.ofMillis((long) (minutes * 60_000))).measure(!only.equals("alpaca"), !only.equals("schwab"), feed);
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
