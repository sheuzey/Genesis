package com.heuzey.genesis;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.Styles;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.alpaca.AlpacaTradeFeed;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.schwab.KeychainSecretStore;
import com.heuzey.genesis.ui.TapePane;
import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Entry point. {@code --feed=} picks the trade source: iex (default), sip, test or replay.
 * {@code --debug} opens the timing box, which Cmd+D also toggles. It never shows on the real feeds.
 */
public class GenesisApp extends Application {

    private TradeFeed feed;
    private AnimationTimer frames;

    @Override
    public void start(Stage stage) {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());

        String choice = getParameters().getNamed().getOrDefault("feed", "iex");
        feed = switch (choice) {
            case "iex" -> alpaca("iex", FeedInfo.IEX);
            case "sip" -> alpaca("sip", FeedInfo.SIP);
            case "test" -> alpaca("test", FeedInfo.TEST);
            case "replay" -> new ReplayFeed();
            default -> throw new IllegalArgumentException("Unknown feed: " + choice);
        };

        SymbolContext context = new SymbolContext();
        TapePane tape = new TapePane(context, feed);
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

        Scene scene = new Scene(new BorderPane(tape, top, null, null, null), 640, 760);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN), tape::toggleDebug);
        if (getParameters().getUnnamed().contains("--debug")) {
            tape.toggleDebug();
        }

        frames = new AnimationTimer() {
            @Override
            public void handle(long now) {
                tape.frame(now);
            }
        };
        frames.start();

        stage.setTitle("Genesis");
        stage.setScene(scene);
        stage.setMinWidth(480);
        stage.setMinHeight(320);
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
        if (feed != null) {
            feed.close();
        }
    }

    private static TradeFeed alpaca(String name, FeedInfo info) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        KeychainSecretStore secrets = new KeychainSecretStore("Genesis");
        return new AlpacaTradeFeed(info, listener -> AlpacaStream.connect(http, AlpacaStream.BASE, name,
                secrets.read(AlpacaStream.KEY_ID).orElseThrow(AlpacaTradeFeed.MissingKeys::new),
                secrets.read(AlpacaStream.SECRET).orElseThrow(AlpacaTradeFeed.MissingKeys::new), listener));
    }

    public static void main(String[] args) {
        launch(args);
    }
}
