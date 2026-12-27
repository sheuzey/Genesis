package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.connections.Connections;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.launch.JavaSettings;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.ui.SavedWindows.Saved;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Every open window. It draws them all from one timer, and reopens the same ones at the next launch. */
public final class LadderWindows {

    /**
     * What the windows share.
     *
     * @param history      for the charts
     * @param news         the news of each stock
     * @param drawings     what the user drew on the charts
     * @param orders       simulated orders, or none for view-only use
     * @param connect      gives the desk for real orders, or null where that is not possible. Asked for only after Go live was clicked, or a real order was cancelled in the blotter
     * @param books        the accounts that the blotter can show, with simulated orders first
     * @param connections  keys and logins, or null on the simulated market
     * @param javaSettings the memory and other options that Java starts with
     * @param onLoad       runs whenever a window loads a symbol
     * @param browser      opens a web page
     */
    public record Services(TradeFeed trades, DepthFeed depth, PriceHistory history, NewsFeed news, Drawings drawings, OrderDesk orders, Supplier<OrderDesk> connect,
                           List<Book> books, Connections connections, JavaSettings javaSettings, Runnable onLoad, Consumer<URI> browser, boolean debug) {
    }

    private static final double STEP = 30;
    private static final long SAVE_EVERY = 1_000_000_000L;
    private static final long MEASURE_EVERY = 2_000_000_000L;
    private static final long LOOK_EVERY = 250_000_000L;

    private final Services services;
    private final SavedWindows store;
    /** Back to front. */
    private final List<LadderWindow> windows = new ArrayList<>();
    private List<Saved> saved = List.of();
    private long nextSave;
    private final ResourceUse resources = new ResourceUse();
    private long nextMeasure;
    private long nextLook;
    private ConnectionsWindow connections;
    private JavaWindow javaWindow;
    /** Null until it is opened for the first time. */
    private BlotterWindow blotter;
    private SavedBlotter savedBlotter;
    /** True from a window closing until the closing has settled. */
    private boolean settling;
    private final AnimationTimer frames = new AnimationTimer() {
        @Override
        public void handle(long now) {
            for (LadderWindow w : List.copyOf(windows)) {
                w.frame(now);
            }
            if (blotter != null) {
                blotter.frame(now, windows.stream().anyMatch(LadderWindow::isLive));
            }
            if (now >= nextSave) {
                nextSave = now + SAVE_EVERY;
                save();
            }
            if (services.connections != null && now >= nextLook) {
                nextLook = now + LOOK_EVERY;
                windows.forEach(w -> w.show(services.connections));
                if (connections != null) {
                    connections.update();
                }
            }
            if (now >= nextMeasure) {
                nextMeasure = now + MEASURE_EVERY;
                resources.read(System.nanoTime());
                windows.forEach(w -> w.show(resources));
            }
        }
    };

    public LadderWindows(Services services, SavedWindows store) {
        this.services = services;
        this.store = store;
    }

    /**
     * Opens the windows of the last launch, or one if there are none.
     *
     * @param first  the stage JavaFX made for the app
     * @param symbol loaded in that one window, or null
     */
    public void start(Stage first, String symbol) {
        List<Saved> last = store.load(screens());
        if (last.isEmpty()) {
            LadderWindow w = open(first, SavedWindows.first(screens()));
            if (symbol != null) {
                w.load(symbol);
            }
        }
        for (int i = 0; i < last.size(); i++) {
            open(i == 0 ? first : new Stage(), last.get(i));
        }
        savedBlotter = store.blotter();
        if (savedBlotter != null && savedBlotter.open()) {
            openBlotter(first);
            windows.getLast().toFront();
        }
        frames.start();
    }

    public void stop() {
        frames.stop();
    }

    void openConnections(Stage over) {
        if (connections == null) {
            connections = new ConnectionsWindow(services.connections);
        }
        connections.open(over);
    }

    void openJavaSettings(Stage over) {
        if (javaWindow == null) {
            javaWindow = new JavaWindow(services.javaSettings);
        }
        javaWindow.open(over);
    }

    /** Opens the one blotter, or brings it to the front. */
    void openBlotter(Stage over) {
        if (blotter == null) {
            blotter = new BlotterWindow(savedBlotter != null ? savedBlotter : SavedBlotter.first(over.getX(), over.getY()), this, services);
        }
        blotter.open();
    }

    void openBeside(LadderWindow from) {
        Saved s = from.state();
        open(new Stage(), new Saved(s.x() + STEP, s.y() + STEP, s.width(), s.height(), s.divider(), s.share(), s.charts(), null,
                s.settings().another()));
    }

    private LadderWindow open(Stage stage, Saved place) {
        LadderWindow w = new LadderWindow(stage, SavedWindows.onScreen(place, screens()), this, services);
        // Showing it can already have brought it to the front.
        if (!windows.contains(w)) {
            windows.add(w);
        }
        w.show(resources);
        if (services.connections != null) {
            w.show(services.connections);
        }
        return w;
    }

    static List<Rectangle2D> screens() {
        List<Rectangle2D> result = new ArrayList<>();
        result.add(Screen.getPrimary().getVisualBounds());
        Screen.getScreens().forEach(s -> result.add(s.getVisualBounds()));
        return result;
    }

    void toFront(LadderWindow w) {
        if (windows.remove(w)) {
            windows.add(w);
        }
    }

    /**
     * Quitting closes every window in one go, and all of them must come back. So the set is only saved again
     * once that has settled, and never when no window is left.
     */
    void closed(LadderWindow w) {
        windows.remove(w);
        if (windows.isEmpty()) {
            // By themselves these would keep the app running.
            if (connections != null) {
                connections.close();
            }
            if (javaWindow != null) {
                javaWindow.close();
            }
            if (blotter != null) {
                blotter.close();
            }
        }
        settle();
    }

    void blotterClosed() {
        settle();
    }

    private void settle() {
        settling = true;
        Platform.runLater(() -> {
            settling = false;
            save();
        });
    }

    /** Also runs just before a window closes. */
    void save() {
        if (settling) {
            return;
        }
        List<Saved> now = windows.stream().map(LadderWindow::state).toList();
        if (!now.isEmpty() && !now.equals(saved)) {
            saved = now;
            store.save(now);
        }
        SavedBlotter place = blotter == null ? null : blotter.state();
        if (!now.isEmpty() && place != null && !place.equals(savedBlotter)) {
            savedBlotter = place;
            store.save(place);
        }
    }
}
