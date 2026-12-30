package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import com.heuzey.genesis.alpaca.AlpacaNews;
import com.heuzey.genesis.alpaca.AlpacaPrices;
import com.heuzey.genesis.alpaca.AlpacaRest;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.alpaca.AlpacaTradeFeed;
import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.databento.DatabentoFeed;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.JoinedNews;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.launch.JavaSettings;
import com.heuzey.genesis.marketnews.MarketNews;
import com.heuzey.genesis.marketnews.MarketNewsRest;
import com.heuzey.genesis.marketnews.MarketNewsStream;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.orders.OrderGateway;
import com.heuzey.genesis.orders.OrderLog;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.SessionClock;
import com.heuzey.genesis.orders.SimulatedGateway;
import com.heuzey.genesis.schwab.SchwabAccount;
import com.heuzey.genesis.schwab.SchwabAccountFeed;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabDepthFeed;
import com.heuzey.genesis.schwab.SchwabGateway;
import com.heuzey.genesis.schwab.SchwabHours;
import com.heuzey.genesis.schwab.SchwabLogin;
import com.heuzey.genesis.schwab.SchwabPrices;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.sec.SecNews;
import com.heuzey.genesis.sec.SecRest;
import com.heuzey.genesis.secrets.KeychainSecretStore;
import com.heuzey.genesis.secrets.SecretStore;
import com.heuzey.genesis.ui.Chime;
import com.heuzey.genesis.ui.LadderWindows;
import com.heuzey.genesis.ui.SavedWindows;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Entry point. {@code --feed=} picks the data: sip (default, all exchanges, needs a paid Alpaca plan) or iex
 * (free) for live trades with Schwab depth, databento for trades and live depth from Databento, test for Alpaca's test
 * stream, or replay for a made-up market. {@code --debug} opens the timing box, which Cmd+D also toggles. It never shows
 * on the real feeds.
 *
 * <p>Orders are simulated at every launch. On the real feeds the user can switch to real ones with the Go live button in
 * the window, but not yet with Databento, whose prices have to be checked first. No option does that. {@code --view-only}
 * shows the real position and orders, without order entry. {@code --time=08:30} sets the replay's starting time in New
 * York, to try the other sessions.
 */
public class GenesisApp extends Application {

    /** One for real and simulated orders. */
    private static final Chime CHIME = new Chime();

    /** @param closing what to close at the end, in this order */
    private record Setup(LadderWindows.Services services, List<AutoCloseable> closing) {
    }

    /**
     * What was chosen at the start.
     *
     * @param feed    the name of the data to use
     * @param time    when the replay begins, in New York
     * @param browser opens a web page
     */
    private record Launch(String feed, boolean viewOnly, LocalTime time, boolean debug, Drawings drawings, JavaSettings javaSettings, Consumer<URI> browser) {
    }

    private Setup setup;
    private LadderWindows windows;

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
        String choice = getParameters().getNamed().getOrDefault("feed", AlpacaStream.ALL_EXCHANGES);
        boolean madeUp = choice.equals("replay") || choice.equals("test");
        String set = madeUp ? choice : "real";
        Path folder = Path.of(System.getProperty("user.home"), "Library", "Application Support", "Genesis");
        JavaSettings javaSettings = new JavaSettings(folder);
        Thread.startVirtualThread(() -> {
            try {
                javaSettings.sync();
            } catch (IOException e) {
                // Then the next launch starts Java like this one.
            }
        });
        setup = connect(new Launch(choice, getParameters().getUnnamed().contains("--view-only"),
                LocalTime.parse(getParameters().getNamed().getOrDefault("time", "10:00")), getParameters().getUnnamed().contains("--debug"),
                new Drawings(folder.resolve("drawings.json"), set), javaSettings,
                // Unlike the open command, this keeps the address out of the list of running programs.
                page -> Platform.runLater(() -> getHostServices().showDocument(page.toString()))));
        windows = new LadderWindows(setup.services, new SavedWindows(folder.resolve("windows.json"), set));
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

    private static Setup connect(Launch launch) {
        return switch (launch.feed) {
            case "replay" -> replay(launch);
            case "test" -> testStream(launch);
            case "iex" -> real(FeedInfo.IEX, launch);
            case "sip" -> real(FeedInfo.SIP, launch);
            case "databento" -> real(null, launch);
            default -> throw new IllegalArgumentException("Unknown feed: " + launch.feed);
        };
    }

    private static Setup replay(Launch launch) {
        ReplayFeed replay = new ReplayFeed();
        SessionClock clock = SessionClock.weekdays(startingAt(launch.time));
        return simulated(launch, replay, replay.depth(), replay.history(), replay.news(), clock, null, false, null, null, () -> {
        }, new CopyOnWriteArrayList<>());
    }

    /** Alpaca's made-up trades, which come at any time of the day. */
    private static Setup testStream(Launch launch) {
        SecretStore secrets = new KeychainSecretStore();
        AlpacaTradeFeed trades = trades(FeedInfo.TEST, launch, http(), secrets);
        Connections connections = new Connections(secrets, null, null, null, new Connections.Provider(trades::connection, () -> trades.connect(true)),
                null, null, null, Clock.systemUTC(), ZoneId.systemDefault());
        String why = "The test feed has trades only";
        return simulated(launch, trades, DepthFeed.none(why), null, NewsFeed.none(why), SessionClock.weekdays(Clock.systemUTC()), null, false, null, connections, () -> {
        }, new CopyOnWriteArrayList<>(List.of(connections)));
    }

    private static HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    private static AlpacaTradeFeed trades(FeedInfo info, Launch launch, HttpClient http, SecretStore secrets) {
        return new AlpacaTradeFeed(info, listener -> AlpacaStream.connect(http, AlpacaStream.BASE, launch.feed, secrets, listener));
    }

    /**
     * Live data from Schwab and Alpaca or Databento, and the one Schwab account.
     *
     * @param info Alpaca's feed, or null for Databento
     */
    private static Setup real(FeedInfo info, Launch launch) {
        HttpClient http = http();
        SecretStore secrets = new KeychainSecretStore();
        AlpacaTradeFeed alpaca = info == null ? null : trades(info, launch, http, secrets);
        DatabentoFeed databento = info == null ? new DatabentoFeed(secrets) : null;
        TradeFeed trades = info == null ? databento : alpaca;
        URI api = SchwabAuth.API;
        SchwabAuth auth = new SchwabAuth(http, api, secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, api, auth);
        AlpacaRest archive = new AlpacaRest(http, AlpacaRest.BASE, secrets);
        PriceHistory prices = new SchwabPrices(rest, new AlpacaPrices(archive));
        SchwabAccount number = new SchwabAccount(rest);
        SchwabAccountFeed account = new SchwabAccountFeed(rest, number);
        SchwabHours hours = new SchwabHours(rest, Clock.systemUTC());
        SessionClock clock = new SessionClock(Clock.systemUTC(), hours);
        SchwabDepthFeed.Connector connector = listener -> SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener);
        SchwabDepthFeed depth = new SchwabDepthFeed(connector, rest, account::onActivity);
        AlpacaNews articles = new AlpacaNews(archive, listener -> AlpacaStream.news(http, AlpacaStream.BASE, secrets, listener),
                () -> alpaca == null || alpaca.connection() != null && alpaca.connection().status() == FeedEvent.Status.LIVE);
        MarketNews releases = new MarketNews(http, MarketNewsStream.ADDRESS, new MarketNewsRest(http, MarketNewsRest.BASE, secrets));
        SecNews filings = new SecNews(new SecRest(http, SecRest.DATA, SecRest.SITE, secrets));
        NewsFeed news = new JoinedNews(new JoinedNews.Source("Schwab", depth.news()), new JoinedNews.Source("Alpaca", articles),
                new JoinedNews.Source("MarketNewsAPI", releases), new JoinedNews.Source("SEC", filings));
        Connections connections = new Connections(secrets, auth, new SchwabLogin(auth, launch.browser::accept), new Connections.Provider(depth::connection, () -> {
            // The new login can be for another account, so ask for it again before anything reads or trades.
            number.forget();
            depth.connect(false);
            account.refresh();
            hours.refresh();
        }), new Connections.Provider(alpaca == null ? () -> null : alpaca::connection, () -> {
            if (alpaca != null) {
                alpaca.connect(true);
            }
            articles.retry();
        }), databento == null ? null : new Connections.Provider(databento::connection, databento::connect), new Connections.Provider(releases::connection, releases::retry),
                new Connections.Provider(filings::connection, filings::retry), Clock.systemUTC(), ZoneId.systemDefault());
        if (launch.viewOnly) {
            OrderDesk desk = new OrderDesk(OrderGateway.none("View only"), account, new OrderRules(), clock, OrderLog.NONE,
                    OrderManager.Timing.NORMAL, "View only");
            desk.onFill(CHIME::play);
            return new Setup(new LadderWindows.Services(trades, depth, prices, news, launch.drawings, desk, null, List.of(new Book("Schwab", true, account, null)), connections, launch.javaSettings,
                    hours::refresh, launch.browser, launch.debug),
                    List.of(connections, trades, depth, articles, releases, filings, desk, account, hours));
        }
        List<AutoCloseable> closing = new CopyOnWriteArrayList<>(List.of(connections, articles, releases, filings, account, hours));
        // Every window trades the same account, so they share one desk. The first to go live makes it, or a cancel in the blotter.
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
        // Real orders at prices that nobody has compared with the market yet would be a gamble. Cancelling is fine.
        return simulated(launch, trades, depth, prices, news, clock, live, databento == null, account, connections, hours::refresh, closing);
    }

    private static Path logs() {
        return Path.of(System.getProperty("user.home"), "Library", "Logs", "Genesis");
    }

    /**
     * Real or made-up prices, starting with pretend orders.
     *
     * @param live    makes the desk for real orders, or null where there are none
     * @param goLive  whether a window can switch to them. Without it the blotter can still cancel them
     * @param account the real account, or null where there is none
     */
    private static Setup simulated(Launch launch, TradeFeed trades, DepthFeed depth, PriceHistory history, NewsFeed news, SessionClock clock,
                                   Supplier<OrderDesk> live, boolean goLive, AccountFeed account, Connections connections, Runnable onLoad, List<AutoCloseable> closing) {
        SimulatedGateway broker = new SimulatedGateway(clock, Duration.ofMillis(40), 300);
        OrderDesk desk = new OrderDesk(broker, broker, new OrderRules(), clock, new OrderLog(logs(), "sim"), OrderManager.Timing.NORMAL, null);
        desk.onFill(CHIME::play);
        DepthFeed watched = broker.watching(depth);
        closing.addAll(0, List.of(trades, watched, desk, broker));
        Book pretend = new Book("Simulated", false, broker, () -> desk);
        List<Book> books = account == null ? List.of(pretend) : List.of(pretend, new Book("Schwab", true, account, live));
        return new Setup(new LadderWindows.Services(trades, watched, history, news, launch.drawings, desk, goLive ? live : null, books, connections, launch.javaSettings, onLoad,
                launch.browser, launch.debug), closing);
    }

    /** A clock that reads this time in New York now, on a weekday, and runs at normal speed. */
    private static Clock startingAt(LocalTime time) {
        LocalDate date = LocalDate.now(FeedInfo.MARKET);
        while (FeedInfo.isWeekend(date)) {
            date = date.plusDays(1);
        }
        Clock real = Clock.tick(Clock.system(ZoneOffset.UTC), Duration.ofMillis(1));
        return Clock.offset(real, Duration.between(real.instant(), date.atTime(time).atZone(FeedInfo.MARKET).toInstant()));
    }

    public static void main(String[] args) {
        launch(args);
    }
}
