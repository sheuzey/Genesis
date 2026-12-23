package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.Styles;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.alpaca.AlpacaTradeFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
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
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.schwab.SecretStore;
import com.heuzey.genesis.ui.LadderPane;
import com.heuzey.genesis.ui.ModeSwitch;
import com.heuzey.genesis.ui.TapePane;
import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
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
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Entry point. {@code --feed=} picks the data: iex (default) or sip for live trades with Schwab depth,
 * test for Alpaca's test stream, or replay for a made-up market. {@code --debug} opens the timing box,
 * which Cmd+D also toggles. It never shows on the real feeds.
 *
 * <p>Orders are simulated at every launch. On the real feeds the user can switch to real ones by typing LIVE in
 * the window. No option does that. {@code --view-only} shows the real position and orders, without order entry. {@code --time=08:30} sets the replay's
 * starting time in New York, to try the other sessions.
 */
public class GenesisApp extends Application {

    /** @param live how to trade for real, or null where that is not possible */
    private record Feeds(TradeFeed trades, DepthFeed depth, OrderManager orders, Live live, List<AutoCloseable> others) {
    }

    /** @param connect makes the manager that sends real orders. Called only once the user has typed LIVE. */
    private record Live(Supplier<OrderManager> connect, Callable<Instant> loginExpires) {
    }

    private Feeds feeds;
    private AnimationTimer frames;

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());

        String choice = getParameters().getNamed().getOrDefault("feed", "iex");
        SymbolContext context = new SymbolContext();
        feeds = connect(choice, getParameters().getUnnamed().contains("--view-only"),
                LocalTime.parse(getParameters().getNamed().getOrDefault("time", "10:00")), context);

        LadderPane ladder = new LadderPane(context, feeds.depth, feeds.orders);
        TapePane tape = new TapePane(context, feeds.trades);
        tape.alsoShow(ladder::timings);
        TextField symbol = new TextField();
        symbol.setPromptText("Symbol");
        symbol.setPrefColumnCount(8);
        symbol.setOnAction(e -> symbol.pseudoClassStateChanged(Styles.STATE_DANGER, !context.load(symbol.getText())));
        context.onChange(s -> {
            symbol.setText(s);
            symbol.selectAll();
            stage.setTitle("Genesis: " + s);
        });

        Label name = new Label("Genesis");
        name.getStyleClass().add(Styles.TITLE_4);
        HBox top = new HBox(14, name, symbol);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(10, 14, 10, 14));
        top.setStyle("-fx-border-color: transparent transparent #21262d transparent;");

        SplitPane views = new SplitPane(ladder, tape);
        views.setDividerPositions(0.6);
        BorderPane root = new BorderPane(views, top, null, null, null);
        if (feeds.live != null) {
            ModeSwitch mode = new ModeSwitch(ladder, feeds.orders, feeds.live.connect, feeds.live.loginExpires, root);
            mode.setMinWidth(0);
            HBox.setHgrow(mode, Priority.ALWAYS);
            top.getChildren().add(mode);
        }
        Scene scene = new Scene(root, 1300, 880);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN), tape::toggleDebug);
        if (getParameters().getUnnamed().contains("--debug")) {
            tape.toggleDebug();
        }

        frames = new AnimationTimer() {
            @Override
            public void handle(long now) {
                ladder.frame(now);
                tape.frame(now);
            }
        };
        frames.start();

        stage.setTitle("Genesis");
        stage.setScene(scene);
        stage.setMinWidth(660);
        stage.setMinHeight(560);
        stage.show();
        symbol.requestFocus();
        if (choice.equals("test")) {
            context.load("FAKEPACA");
        } else if (choice.equals("replay")) {
            context.load("DEMO");
        }
    }

    @Override
    public void stop() {
        if (frames != null) {
            frames.stop();
        }
        if (feeds != null) {
            feeds.trades.close();
            feeds.depth.close();
            feeds.orders.close();
            for (AutoCloseable other : feeds.others) {
                try {
                    other.close();
                } catch (Exception e) {
                    // The app is closing anyway.
                }
            }
        }
    }

    private static Feeds connect(String choice, boolean viewOnly, LocalTime replayTime, SymbolContext context) {
        if (choice.equals("replay")) {
            ReplayFeed replay = new ReplayFeed();
            return simulated(replay, replay.depth(), SessionClock.weekdays(startingAt(replayTime)), null, new CopyOnWriteArrayList<>());
        }
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        SecretStore secrets = new KeychainSecretStore("Genesis");
        FeedInfo info = switch (choice) {
            case "iex" -> FeedInfo.IEX;
            case "sip" -> FeedInfo.SIP;
            case "test" -> FeedInfo.TEST;
            default -> throw new IllegalArgumentException("Unknown feed: " + choice);
        };
        TradeFeed trades = new AlpacaTradeFeed(info, listener -> AlpacaStream.connect(http, AlpacaStream.BASE, choice,
                secrets.read(AlpacaStream.KEY_ID).orElseThrow(AlpacaTradeFeed.MissingKeys::new),
                secrets.read(AlpacaStream.SECRET).orElseThrow(AlpacaTradeFeed.MissingKeys::new), listener));
        if (!info.isReal()) {
            return simulated(trades, DepthFeed.none("The test feed has trades only"), SessionClock.weekdays(Clock.systemUTC()), null,
                    new CopyOnWriteArrayList<>());
        }
        URI api = SchwabAuth.API;
        SchwabAuth auth = new SchwabAuth(http, api, secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, api, auth);
        SchwabAccount number = new SchwabAccount(rest);
        SchwabAccountFeed account = new SchwabAccountFeed(rest, number);
        SchwabHours hours = new SchwabHours(rest, Clock.systemUTC());
        context.onChange(symbol -> hours.refresh());
        SessionClock clock = new SessionClock(Clock.systemUTC(), hours);
        SchwabDepthFeed.Connector connector = listener -> SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener);
        if (viewOnly) {
            OrderManager orders = new OrderManager(new NoOrders(), account, new OrderRules(), clock, OrderLog.NONE,
                    OrderManager.Timing.NORMAL, "View only");
            return new Feeds(trades, new SchwabDepthFeed(connector, account::refresh), orders, null, List.of(account, hours));
        }
        List<AutoCloseable> closing = new CopyOnWriteArrayList<>(List.of(account, hours));
        Live live = new Live(() -> {
            OrderManager real = new OrderManager(new SchwabGateway(http, api, auth, rest, number), account, new OrderRules(), clock,
                    new OrderLog(logs(), "live"), OrderManager.Timing.LIVE, null);
            closing.add(real::close);
            return real;
        }, () -> auth.current().loginExpires());
        return simulated(trades, new SchwabDepthFeed(connector, account::refresh), clock, live, closing);
    }

    private static Path logs() {
        return Path.of(System.getProperty("user.home"), "Library", "Logs", "Genesis");
    }

    /** Real or made-up prices, starting with pretend orders. */
    private static Feeds simulated(TradeFeed trades, DepthFeed depth, SessionClock clock, Live live, List<AutoCloseable> closing) {
        SimulatedGateway broker = new SimulatedGateway(clock, Duration.ofMillis(40), 300);
        OrderLog log = new OrderLog(logs(), "sim");
        OrderManager orders = new OrderManager(broker, broker, new OrderRules(), clock, log, OrderManager.Timing.NORMAL, null);
        closing.add(broker);
        return new Feeds(trades, broker.watching(depth), orders, live, closing);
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
