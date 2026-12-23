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
import com.heuzey.genesis.schwab.SchwabAccountFeed;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabDepthFeed;
import com.heuzey.genesis.schwab.SchwabHours;
import com.heuzey.genesis.schwab.SchwabRest;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.schwab.SecretStore;
import com.heuzey.genesis.ui.LadderPane;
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
import javafx.stage.Stage;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Entry point. {@code --feed=} picks the data: iex (default) or sip for live trades with Schwab depth,
 * test for Alpaca's test stream, or replay for a made-up market. {@code --debug} opens the timing box,
 * which Cmd+D also toggles. It never shows on the real feeds.
 *
 * <p>Orders are always simulated: there is no code here that can send one to Schwab. {@code --view-only}
 * shows the real position and orders instead, without order entry. {@code --time=08:30} sets the replay's
 * starting time in New York, to try the other sessions.
 */
public class GenesisApp extends Application {

    private record Feeds(TradeFeed trades, DepthFeed depth, OrderManager orders, List<AutoCloseable> others) {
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
        Scene scene = new Scene(new BorderPane(views, top, null, null, null), 1300, 880);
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
            return simulated(replay, replay.depth(), SessionClock.weekdays(startingAt(replayTime)), List.of());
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
            return simulated(trades, DepthFeed.none("The test feed has trades only"), SessionClock.weekdays(Clock.systemUTC()), List.of());
        }
        SchwabAuth auth = new SchwabAuth(http, SchwabAuth.API, secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, SchwabAuth.API, auth);
        SchwabHours hours = new SchwabHours(rest, Clock.systemUTC());
        context.onChange(symbol -> hours.refresh());
        SessionClock clock = new SessionClock(Clock.systemUTC(), hours);
        SchwabDepthFeed.Connector connector = listener -> SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener);
        if (viewOnly) {
            SchwabAccountFeed account = new SchwabAccountFeed(rest);
            OrderManager orders = new OrderManager(new NoOrders(), account, new OrderRules(), clock, OrderLog.NONE,
                    OrderManager.Timing.NORMAL, "View only");
            return new Feeds(trades, new SchwabDepthFeed(connector, account::refresh), orders, List.of(account, hours));
        }
        return simulated(trades, new SchwabDepthFeed(connector, () -> {
        }), clock, List.of(hours));
    }

    /** Real or made-up prices, and always pretend orders. */
    private static Feeds simulated(TradeFeed trades, DepthFeed depth, SessionClock clock, List<AutoCloseable> others) {
        SimulatedGateway broker = new SimulatedGateway(clock, Duration.ofMillis(40), 300);
        OrderLog log = new OrderLog(Path.of(System.getProperty("user.home"), "Library", "Logs", "Genesis"));
        OrderManager orders = new OrderManager(broker, broker, new OrderRules(), clock, log, OrderManager.Timing.NORMAL, null);
        List<AutoCloseable> closing = new java.util.ArrayList<>(others);
        closing.add(broker);
        return new Feeds(trades, broker.watching(depth), orders, closing);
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
