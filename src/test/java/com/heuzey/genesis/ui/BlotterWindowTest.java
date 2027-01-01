package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.testing.Fx;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlotterWindowTest {

    private static final long SECOND = 1_000_000_000L;

    @TempDir
    private Path folder;

    @BeforeAll
    static void start() {
        Fx.start();
    }

    private static Book book(String name, boolean real) {
        return new Book(name, real, (AccountFeed) Proxy.newProxyInstance(AccountFeed.class.getClassLoader(), new Class<?>[]{AccountFeed.class}, (p, m, args) -> {
            if (m.getName().equals("followDay")) {
                ((AccountFeed.DayListener) args[0]).onDay(AccountDay.of(LocalDate.of(2026, 12, 23), List.of(), Map.of(), 0));
            }
            return null;
        }), null);
    }

    private BlotterWindow window(Book... books) {
        LadderWindows.Services services = new LadderWindows.Services(null, DepthFeed.none(""), null, null, null, null, null, List.of(books), null, null, null, null, false, null);
        return new BlotterWindow(SavedBlotter.first(0, 0), new LadderWindows(services, new SavedWindows(folder.resolve("windows.json"), "real")), services);
    }

    private static Stream<Node> all(Node n) {
        return Stream.concat(Stream.of(n), n instanceof Parent p ? p.getChildrenUnmodifiable().stream().flatMap(BlotterWindowTest::all) : Stream.empty());
    }

    /** Everything in the window that shows. */
    private static Stream<Node> shown() {
        return Window.getWindows().stream().filter(w -> w instanceof Stage s && "Genesis: Blotter".equals(s.getTitle())).flatMap(w -> all(w.getScene().getRoot()));
    }

    private static List<ToggleButton> choices() {
        return shown().filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast).toList();
    }

    private static List<String> chosen() {
        return choices().stream().filter(ToggleButton::isSelected).map(ToggleButton::getText).toList();
    }

    @Test
    void opensWithTheRealAccountWhileEveryLadderIsSimulated() throws Exception {
        Fx.run(() -> {
            BlotterWindow w = window(book("Simulated", false), book("Schwab", true));
            w.open();
            w.frame(SECOND, false);
            assertEquals(List.of("Schwab"), chosen());

            choices().getFirst().fire();
            w.frame(2 * SECOND, false);
            assertEquals(List.of("Simulated"), chosen());
            w.frame(3 * SECOND, true);
            assertEquals(List.of("Schwab"), chosen());
            w.frame(4 * SECOND, false);
            assertEquals(List.of("Schwab"), chosen(), "the day stays when the ladder goes back");

            choices().getFirst().fire();
            w.close();
            w.open();
            assertEquals(List.of("Schwab"), chosen());
            w.close();
        });
    }

    @Test
    void theSimulatedMarketHasOnlyItsOwn() throws Exception {
        Fx.run(() -> {
            BlotterWindow w = window(book("Simulated", false));
            w.open();
            w.frame(SECOND, false);
            assertEquals(List.of(), choices());
            assertEquals(1, shown().filter(n -> n instanceof Label l && l.getText().equals("SIMULATED")).count());
            w.close();
        });
    }
}
