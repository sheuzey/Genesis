package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaPrices;
import com.heuzey.genesis.alpaca.AlpacaRest;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.ShareClass;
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
import tools.jackson.databind.JsonNode;

import java.io.Console;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.file.Path;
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

/** The console tool. It only reads: nothing here can place an order. */
public final class MeasureCli {

    private static final String USAGE = """
            Usage: ./measure <command>

              keys             Store the keys for Schwab, Alpaca and MarketNewsAPI in the macOS Keychain
              login            Log in to Schwab in the browser (needed about every 7 days)
              check            Test the login, account access, market hours and stream address
              news SYMBOL      List what each source of news has for one symbol
              preview SYMBOL PRICE
                               Ask Schwab to check 1-share orders at this price. Nothing is ordered
              logout           Delete the stored Schwab login
            """;

    private static final String SYMBOL = "[A-Z][A-Z0-9/]{0,9}";

    private final Access to;

    MeasureCli(Access to) {
        this.to = to;
    }

    public static void main(String[] args) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        MeasureCli cli = new MeasureCli(Access.of(http, new KeychainSecretStore(), SchwabAuth.API, AlpacaRest.BASE,
                MarketNewsRest.BASE, MarketNewsStream.ADDRESS, SecRest.DATA, SecRest.SITE, Path.of("")));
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
            case "news" -> news(args);
            case "preview" -> preview(args);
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
        List<String> hours = hours(to.rest().equityHours());
        System.out.println("Session times: " + (hours.isEmpty() ? "none returned, market may be closed today" : String.join("; ", hours)));
        SchwabPrices prices = new SchwabPrices(to.rest(), new AlpacaPrices(to.archive()));
        List<Bar> days = prices.days("SPY");
        System.out.println("Daily prices: " + (days.isEmpty() ? "MISSING" : "OK, " + days.size() + " days from " + day(days.getFirst()) + " to " + day(days.getLast())));
        List<Bar> minutes = prices.minutes("SPY", 1, Instant.now().minus(Duration.ofDays(5)));
        System.out.println("One-minute prices: " + (minutes.isEmpty() ? "MISSING"
                : "OK, newest from " + local(Instant.ofEpochSecond(minutes.getLast().time())) + ", now " + local(Instant.now())));
        System.out.println("Alpaca keys: " + (to.secrets().has(AlpacaStream.KEY_ID, AlpacaStream.SECRET) ? "stored" : "MISSING"));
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
        String symbol = symbol(args[1]);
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
        String symbol = args.length == 2 ? symbol(args[1]) : "";
        check(symbol.matches(SYMBOL));
        new NewsCheck(to).list(symbol, Duration.ofSeconds(15));
    }

    private static String symbol(String typed) {
        return ShareClass.withSlash(typed.toUpperCase(Locale.ROOT));
    }

    private static void check(boolean options) {
        if (!options) {
            throw new IllegalArgumentException("Check the options.\n" + USAGE);
        }
    }

    /** Walks Schwab's market hours answer: product, then sessionHours, then a list of start and end times. */
    private static List<String> hours(JsonNode answer) {
        List<String> all = new ArrayList<>();
        for (JsonNode product : answer.path("equity")) {
            product.path("sessionHours").properties().forEach(session -> {
                for (JsonNode span : session.getValue()) {
                    all.add(session.getKey() + " " + span.path("start").asString("?") + " to " + span.path("end").asString("?"));
                }
            });
        }
        return all;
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
