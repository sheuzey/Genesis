package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.BookedTrades;
import com.heuzey.genesis.feed.BookedTrades.Trade;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.testing.Fx;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ToggleButton;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class ExportWindowTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 1, 9);
    private static final Trade TRADE = new Trade(Instant.parse("2026-01-09T15:00:00Z"), "TEST", false, BigDecimal.TEN, BigDecimal.ONE, true, BigDecimal.ZERO, BigDecimal.ZERO);

    @TempDir
    private Path folder;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final AtomicReference<ExportWindow> window = new AtomicReference<>();

    @BeforeAll
    static void start() {
        Fx.start();
        // Otherwise it ends for good once a test closes the only window.
        Platform.setImplicitExit(false);
    }

    /** @param answer what the account gives, or an exception */
    private void open(Object answer, boolean picks) throws Exception {
        AccountFeed account = (AccountFeed) Proxy.newProxyInstance(AccountFeed.class.getClassLoader(), new Class<?>[]{AccountFeed.class}, (p, m, args) -> {
            asked.add(m.getName() + " " + args[0] + " " + args[1]);
            if (answer instanceof Exception e) {
                throw e;
            }
            return answer;
        });
        Fx.run(() -> window.set(new ExportWindow(account, () -> FRIDAY, name -> {
            asked.add(name);
            return picks ? folder.resolve(name) : null;
        })));
    }

    private String save() throws Exception {
        Fx.run(() -> window.get().save.fire());
        until("the end", () -> !window.get().save.isDisabled());
        AtomicReference<String> said = new AtomicReference<>();
        Fx.run(() -> said.set(window.get().result.getText()));
        return said.get();
    }

    private static Stream<Node> all(Node n) {
        return Stream.concat(Stream.of(n), n instanceof Parent p ? p.getChildrenUnmodifiable().stream().flatMap(ExportWindowTest::all) : Stream.empty());
    }

    private static ButtonBase button(String text) {
        return Window.getWindows().stream().filter(w -> w instanceof Stage s && "Genesis: Blotter".equals(s.getTitle())).flatMap(w -> all(w.getScene().getRoot()))
                .filter(n -> n instanceof ButtonBase b && b.getText().equals(text)).map(ButtonBase.class::cast).findFirst().orElseThrow();
    }

    private static Book book(String name, boolean real) {
        return new Book(name, real, (AccountFeed) Proxy.newProxyInstance(AccountFeed.class.getClassLoader(), new Class<?>[]{AccountFeed.class}, (p, m, args) -> null), null);
    }

    @Test
    void theBlotterExportsOnlyRealTrades() throws Exception {
        LadderWindows.Services services = new LadderWindows.Services(null, DepthFeed.none(""), null, null, null, null, null,
                List.of(book("Simulated", false), book("Schwab", true)), null, null, null, null, false, null);
        Fx.run(() -> {
            BlotterWindow w = new BlotterWindow(SavedBlotter.first(0, 0), new LadderWindows(services, new SavedWindows(folder.resolve("windows.json"), "real")), services);
            w.open();
            ((ToggleButton) button("Schwab")).fire();
            assertTrue(button("Export…").isVisible());
            ((ToggleButton) button("Simulated")).fire();
            assertFalse(button("Export…").isVisible());
            w.close();
        });
    }

    @Test
    void savesTodayUnlessMoreDaysAreChosen() throws Exception {
        open(new BookedTrades(List.of(TRADE), 0), true);
        assertEquals("Today, Friday, January 9", window.get().range.getText());
        assertEquals("Saved 1 fill to Genesis trades 2026-01-09.csv.", save());
        assertEquals(List.of("Genesis trades 2026-01-09.csv", "booked 2026-01-09 2026-01-09"), asked);
        assertTrue(Files.readString(folder.resolve("Genesis trades 2026-01-09.csv")).contains("BUY,+10,TO OPEN,TEST,STOCK,1"));

        // Typed, without Return.
        Fx.run(() -> window.get().days.getEditor().setText("7"));
        assertEquals("Wednesday, December 31, 2025 until today, Friday, January 9", window.get().range.getText());
        Fx.run(() -> window.get().days.getEditor().setText("0"));
        save();
        assertEquals("booked 2025-12-31 2026-01-09", asked.getLast());
    }

    @Test
    void saysWhatIsMissing() throws Exception {
        open(new BookedTrades(List.of(TRADE, TRADE), 1), true);
        assertEquals("Saved 2 fills to Genesis trades 2026-01-09.csv. Left out: 1 trade not in stocks, or that Schwab does not count.", save());
    }

    @Test
    void writesNoFileWithoutTrades() throws Exception {
        open(new BookedTrades(List.of(), 0), true);
        assertEquals("There are no stock trades on this day, so nothing was saved.", save());
        assertFalse(Files.exists(folder.resolve("Genesis trades 2026-01-09.csv")));
    }

    @Test
    void keepsAnOlderFileIfSchwabDoesNotAnswer() throws Exception {
        Path file = Files.writeString(folder.resolve("Genesis trades 2026-01-09.csv"), "older");
        open(new IOException("Schwab answered HTTP 500 for the trades"), true);
        assertEquals("Nothing was saved: Schwab answered HTTP 500 for the trades", save());
        assertEquals("older", Files.readString(file));
    }

    @Test
    void asksNobodyIfNoFileIsPicked() throws Exception {
        open(new BookedTrades(List.of(TRADE), 0), false);
        assertEquals("", save());
        assertEquals(List.of("Genesis trades 2026-01-09.csv"), asked);
    }
}
