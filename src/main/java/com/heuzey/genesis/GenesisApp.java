package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.Styles;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.alpaca.AlpacaTradeFeed;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.SimulatedAccount;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.schwab.KeychainSecretStore;
import com.heuzey.genesis.schwab.SchwabAccountFeed;
import com.heuzey.genesis.schwab.SchwabAuth;
import com.heuzey.genesis.schwab.SchwabDepthFeed;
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
import java.time.Clock;
import java.time.Duration;

/**
 * Entry point. {@code --feed=} picks the data: iex (default) or sip for live trades with Schwab depth,
 * test for Alpaca's test stream, or replay for a made-up market. {@code --debug} opens the timing box,
 * which Cmd+D also toggles. It never shows on the real feeds.
 */
public class GenesisApp extends Application {

    private record Feeds(TradeFeed trades, DepthFeed depth, AccountFeed account) {
    }

    private Feeds feeds;
    private AnimationTimer frames;

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());

        String choice = getParameters().getNamed().getOrDefault("feed", "iex");
        feeds = connect(choice);

        SymbolContext context = new SymbolContext();
        LadderPane ladder = new LadderPane(context, feeds.depth, feeds.account, choice.equals("replay"));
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
        views.setDividerPositions(0.56);
        Scene scene = new Scene(new BorderPane(views, top, null, null, null), 1180, 820);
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
        stage.setMinWidth(860);
        stage.setMinHeight(400);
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
            feeds.account.close();
        }
    }

    private static Feeds connect(String choice) {
        if (choice.equals("replay")) {
            ReplayFeed replay = new ReplayFeed();
            return new Feeds(replay, replay.depth(), new SimulatedAccount());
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
            String why = "The test feed has trades only";
            return new Feeds(trades, DepthFeed.none(why), AccountFeed.none(why));
        }
        SchwabAuth auth = new SchwabAuth(http, SchwabAuth.API, secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, SchwabAuth.API, auth);
        SchwabAccountFeed account = new SchwabAccountFeed(rest);
        DepthFeed depth = new SchwabDepthFeed(listener ->
                SchwabStream.connect(http, rest.userPreference(), auth.accessToken(), listener), account::refresh);
        return new Feeds(trades, depth, account);
    }

    public static void main(String[] args) {
        launch(args);
    }
}
