package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.alpaca.AlpacaTradeFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.login.Connections;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.orders.OrderGateway;
import com.heuzey.genesis.orders.OrderLog;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.SessionClock;
import com.heuzey.genesis.orders.SimulatedGateway;
import com.heuzey.genesis.schwab.KeychainSecretStore;
import com.heuzey.genesis.schwab.SchwabAccount;
import com.heuzey.genesis.schwab.SchwabAccountFeed;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabDepthFeed;
import com.heuzey.genesis.schwab.SchwabGateway;
import com.heuzey.genesis.schwab.SchwabHours;
import com.heuzey.genesis.schwab.SchwabLogin;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.schwab.SecretStore;
import com.heuzey.genesis.ui.Chime;
import com.heuzey.genesis.ui.LadderWindows;
import com.heuzey.genesis.ui.SavedWindows;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

import java.net.http.HttpClient;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Entry point. {@code --feed=} picks the data: iex (default) or sip for live trades with Schwab depth,
 * test for Alpaca's test stream, or replay for a made-up market. {@code --debug} opens the timing box,
 * which Cmd+D also toggles. It never shows on the real feeds.
 *
 * <p>Orders are simulated at every launch. On the real feeds the user can switch to real ones with the Go live button in
 * the window. No option does that. {@code --view-only} shows the real position and orders, without order entry. {@code --time=08:30} sets the replay's
 * starting time in New York, to try the other sessions.
 */
public class GenesisApp extends Application {

    /** One for real and simulated orders. */
    private static final Chime CHIME = new Chime();

    /** @param closing what to close at the end, in this order */
    private record Setup(LadderWindows.Services services, List<AutoCloseable> closing) {
    }

    private Setup setup;
    private LadderWindows windows;

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
        String choice = getParameters().getNamed().getOrDefault("feed", "iex");
        setup = connect(choice, getParameters().getUnnamed().contains("--view-only"),
                LocalTime.parse(getParameters().getNamed().getOrDefault("time", "10:00")), getParameters().getUnnamed().contains("--debug"),
                // Unlike the open command, this keeps the address out of the list of running programs.
                page -> Platform.runLater(() -> getHostServices().showDocument(page.toString())));
        boolean madeUp = choice.equals("replay") || choice.equals("test");
        Path file = Path.of(System.getProperty("user.home"), "Library", "Application Support", "Genesis", "windows.json");
        windows = new LadderWindows(setup.services, new SavedWindows(file, madeUp ? choice : "real"));
        windows.start(stage, choice.equals("test") ? "FAKEPACA" : choice.equals("replay") ? "DEMO" : null);
    }

    @Override
    public void stop() {
        if (windows != null) {
            windows.stop();
        }
        if (setup != null) {
            for (AutoCloseable c : setup.closing) {
                try {
                    c.close();
                } catch (Exception e) {
                    // The app is closing anyway.
                }
            }
        }
    }

    private static Setup connect(String choice, boolean viewOnly, LocalTime replayTime, boolean debug, SchwabLogin.Browser browser) {
        if (choice.equals("replay")) {
            ReplayFeed replay = new ReplayFeed();
            return simulated(replay, replay.depth(), SessionClock.weekdays(startingAt(replayTime)), null, null, () -> {
            }, debug, new CopyOnWriteArrayList<>());
        }
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        SecretStore secrets = new KeychainSecretStore("Genesis");
        FeedInfo info = switch (choice) {
            case "iex" -> FeedInfo.IEX;
            case "sip" -> FeedInfo.SIP;
            case "test" -> FeedInfo.TEST;
            default -> throw new IllegalArgumentException("Unknown feed: " + choice);
        };
        AlpacaTradeFeed trades = new AlpacaTradeFeed(info, listener -> AlpacaStream.connect(http, AlpacaStream.BASE, choice,
                secrets.read(AlpacaStream.KEY_ID).orElseThrow(AlpacaTradeFeed.MissingKeys::new),
                secrets.read(AlpacaStream.SECRET).orElseThrow(AlpacaTradeFeed.MissingKeys::new), listener));
        Connections.Provider alpaca = new Connections.Provider(trades::connection, () -> trades.connect(true));
        if (!info.isReal()) {
            Connections connections = new Connections(secrets, null, null, null, alpaca, Clock.systemUTC(), ZoneId.systemDefault());
            return simulated(trades, DepthFeed.none("The test feed has trades only"), SessionClock.weekdays(Clock.systemUTC()), null,
                    connections, () -> {
                    }, debug, new CopyOnWriteArrayList<>(List.of(connections)));
        }
        URI api = SchwabAuth.API;
        SchwabAuth auth = new SchwabAuth(http, api, secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, api, auth);
        SchwabAccount number = new SchwabAccount(rest);
        SchwabAccountFeed account = new SchwabAccountFeed(rest, number);
        SchwabHours hours = new SchwabHours(rest, Clock.systemUTC());
        SessionClock clock = new SessionClock(Clock.systemUTC(), hours);
        SchwabDepthFeed.Connector connector = listener -> SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener);
        SchwabDepthFeed depth = new SchwabDepthFeed(connector, account::refresh);
        Connections connections = new Connections(secrets, auth, new SchwabLogin(auth, browser), new Connections.Provider(depth::connection, () -> {
            // The new login can be for another account, so ask for it again before anything reads or trades.
            number.forget();
            depth.connect(false);
            account.refresh();
            hours.refresh();
        }), alpaca, Clock.systemUTC(), ZoneId.systemDefault());
        if (viewOnly) {
            OrderDesk desk = new OrderDesk(new NoOrders(), account, new OrderRules(), clock, OrderLog.NONE, OrderManager.Timing.NORMAL, "View only");
            desk.onFill(CHIME::play);
            return new Setup(new LadderWindows.Services(trades, depth, desk, null, connections, hours::refresh, debug),
                    List.of(connections, trades, depth, desk, account, hours));
        }
        List<AutoCloseable> closing = new CopyOnWriteArrayList<>(List.of(connections, account, hours));
        // Every window trades the same account, so they share one desk. The first to go live makes it.
        Supplier<OrderDesk> live = new Supplier<>() {
            private OrderDesk desk;

            @Override
            public OrderDesk get() {
                if (desk == null) {
                    desk = new OrderDesk(new SchwabGateway(http, api, auth, rest, number), account, new OrderRules(), clock,
                            new OrderLog(logs(), "live"), OrderManager.Timing.LIVE, null);
                    desk.onFill(CHIME::play);
                    closing.addFirst(desk);
                }
                return desk;
            }
        };
        return simulated(trades, depth, clock, live, connections, hours::refresh, debug, closing);
    }

    private static Path logs() {
        return Path.of(System.getProperty("user.home"), "Library", "Logs", "Genesis");
    }

    /** Real or made-up prices, starting with pretend orders. */
    private static Setup simulated(TradeFeed trades, DepthFeed depth, SessionClock clock, Supplier<OrderDesk> live,
                                   Connections connections, Runnable onLoad, boolean debug, List<AutoCloseable> closing) {
        SimulatedGateway broker = new SimulatedGateway(clock, Duration.ofMillis(40), 300);
        OrderDesk desk = new OrderDesk(broker, broker, new OrderRules(), clock, new OrderLog(logs(), "sim"), OrderManager.Timing.NORMAL, null);
        desk.onFill(CHIME::play);
        DepthFeed watched = broker.watching(depth);
        closing.addAll(0, List.of(trades, watched, desk, broker));
        return new Setup(new LadderWindows.Services(trades, watched, desk, live, connections, onLoad, debug), closing);
    }

    /** A clock that reads this time in New York now, on a weekday, and runs at normal speed. */
    private static Clock startingAt(LocalTime time) {
        LocalDate date = LocalDate.now(FeedInfo.MARKET);
        while (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            date = date.plusDays(1);
        }
        Clock real = Clock.tick(Clock.system(ZoneOffset.UTC), Duration.ofMillis(1));
        return Clock.offset(real, Duration.between(real.instant(), date.atTime(time).atZone(FeedInfo.MARKET).toInstant()));
    }

    /** For view-only use, where nothing may be sent. */
    private static final class NoOrders implements OrderGateway {
        @Override
        public Result place(OrderRequest request) {
            return new Rejected("View only");
        }

        @Override
        public Result replace(String id, OrderRequest request) {
            return new Rejected("View only");
        }

        @Override
        public Result cancel(String id) {
            return new Rejected("View only");
        }

        @Override
        public Optional<String> find(OrderRequest request, java.time.Instant sentAt, Set<String> known) {
            return Optional.empty();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
