package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.ReplayFeed;
import com.heuzey.genesis.feed.StockHalt;
import com.heuzey.genesis.scanner.HaltList;
import com.heuzey.genesis.scanner.Halted;
import com.heuzey.genesis.scanner.Listing;
import com.heuzey.genesis.scanner.MadeUpScan;
import com.heuzey.genesis.scanner.Mover;
import com.heuzey.genesis.scanner.Runner;
import com.heuzey.genesis.scanner.Runs;
import com.heuzey.genesis.scanner.ScanFilter;
import com.heuzey.genesis.scanner.Scanner;
import com.heuzey.genesis.scanner.Traded;
import com.heuzey.genesis.testing.Fx;
import com.heuzey.genesis.ui.TableCanvas.Cells;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class ScannerWindowTest {

    private static final long SECOND = 1_000_000_000L;
    private static final Instant NOW = Instant.parse("2026-01-05T15:00:00Z");

    private final AtomicInteger pings = new AtomicInteger();
    @TempDir
    private Path folder;

    @BeforeAll
    static void toolkit() {
        Fx.start();
    }

    private static Stream<Node> all(Node n) {
        return Stream.concat(Stream.of(n), n instanceof Parent p ? p.getChildrenUnmodifiable().stream().flatMap(ScannerWindowTest::all) : Stream.empty());
    }

    private static Stream<Node> shown() {
        return Window.getWindows().stream().filter(w -> w instanceof Stage s && "Genesis: Scanner".equals(s.getTitle())).flatMap(w -> all(w.getScene().getRoot()));
    }

    private static boolean says(String text) {
        return shown().anyMatch(n -> n instanceof Labeled l && l.getText() != null && l.getText().contains(text));
    }

    private static List<String> texts(TableCanvas.Row row) {
        return ((Cells) row).cells().stream().map(TableCanvas.Cell::text).toList();
    }

    private ScannerWindow window(Scanner scanner) {
        LadderWindows.Tools tools = new LadderWindows.Tools(null, scanner, new HaltList(List::of, null, scanner), null, pings::incrementAndGet);
        LadderWindows.Services services = new LadderWindows.Services(null, null, null, null, null, null, null, List.of(), null, null, null, null, false, tools);
        return new ScannerWindow(SavedScanner.first(0, 0), new LadderWindows(services, new SavedWindows(folder.resolve("windows.json"), "real")), tools);
    }

    @Test
    void looksOnlyWhileItIsOpenAndKeepsItsNumbers() throws Exception {
        Scanner scanner = new Scanner(new MadeUpScan(), MadeUpScan::floats, null);
        ScannerWindow[] window = new ScannerWindow[1];
        Fx.run(() -> {
            window[0] = window(scanner);
            window[0].open();
        });
        until("the first list", () -> scanner.result().at() != null);
        Fx.run(() -> {
            window[0].frame(SECOND);
            assertTrue(says("of 8 stocks at"));
            List<TextField> boxes = shown().filter(TextField.class::isInstance).map(TextField.class::cast).toList();
            assertEquals(List.of("1", "20", "20", "5", "2", "10", "5"), boxes.stream().map(TextField::getText).toList());
            boxes.getFirst().setText("0.5");
            boxes.get(1).setText("");
            boxes.get(5).setText("7x");
            boxes.get(5).setText("12.5");
            boxes.get(4).setText("99");
            boxes.get(5).fireEvent(new ActionEvent());
            SavedScanner saved = window[0].state();
            assertEquals(new ScanFilter(5_000, 0, 12.5, 5, 20_000_000, false, 5, 10), saved.filter());
            assertTrue(saved.alarm() && saved.sound() && saved.open());
            window[0].close();
            assertFalse(window[0].state().open());
            assertEquals(saved.filter(), window[0].state().filter());
        });
        int stocks = scanner.result().stocks();
        assertEquals(8, stocks);
    }

    @Test
    void aStockThatStartsToRunIsListedAndHeard() throws Exception {
        ReplayFeed feed = new ReplayFeed();
        Scanner scanner = new Scanner(new MadeUpScan(), MadeUpScan::floats, feed);
        ScannerWindow[] window = new ScannerWindow[1];
        Fx.run(() -> {
            window[0] = window(scanner);
            // The made-up stocks move all the time.
            window[0].open();
            TextField rise = shown().filter(TextField.class::isInstance).map(TextField.class::cast).toList().get(3);
            rise.setText("0.2");
            rise.fireEvent(new ActionEvent());
        });
        until("a run", () -> !scanner.runners().isEmpty());
        until("the sound", () -> pings.get() > 0);
        Fx.run(() -> {
            window[0].frame(SECOND);
            assertTrue(says("Listening to every trade of "));
            window[0].close();
        });
        feed.close();
    }

    @Test
    void theRowsSayHowAStockRuns() {
        Listing up = new Listing("UP", "Up Inc.", 20_000, 1_000_000, null);
        Runner on = new Runner(up, new Runs.Run("UP", NOW, 26_000, 8.26, 120_500, true, NOW), 30, 4_200_000L, null);
        Runner over = new Runner(new Listing("B", "", 0, 0, null), new Runs.Run("B", NOW.minusSeconds(600), 20_000, 1.5, 900, false, NOW.minusSeconds(500)), Double.NaN, null, null);
        List<TableCanvas.Row> rows = ScannerTables.runners(List.of(on, over), Set.of(), NOW);
        assertEquals(List.of("UP", "Up Inc.", "10:00:00", "2.60", "+8.3%", "+30.0%", "121K", "4.2M", ""), texts(rows.getFirst()));
        assertEquals(List.of("B", "", "09:50:00", "2.00", "+1.5%", "–", "900", "–", ""), texts(rows.getLast()));
        assertNotEquals(((Cells) rows.getFirst()).cells().get(4).color(), ((Cells) rows.getLast()).cells().get(4).color(), "one of them is over");
    }

    @Test
    void withoutAllStocksItStillListsTheHalts() throws Exception {
        Fx.run(() -> {
            ScannerWindow w = window(null);
            w.open();
            w.frame(SECOND);
            assertTrue(says("Halts"));
            w.close();
        });
    }

    @Test
    void theRowsSayWhatMoved() {
        Listing up = new Listing("UP", "Up Inc.", 20_000, 1_000_000, null);
        Headline news = new Headline("1", NOW, "Results", "Benzinga", "", List.of("UP"), null);
        List<TableCanvas.Row> rows = ScannerTables.movers(List.of(new Mover(up, new Traded(26_000, 120_500_000, NOW), 30, 120.5, 4_200_000L, news, NOW),
                new Mover(new Listing("B", "", 1, 0, null), new Traded(2 * Px.DOLLAR, 900, NOW), 1_136.64, Double.NaN, null, null, Instant.MIN)), Set.of("UP"), NOW);
        assertEquals(List.of("UP", "Up Inc.", "2.60", "+30.0%", "121M", "121x", "4.2M", "Results"), texts(rows.getFirst()));
        assertEquals(List.of("B", "", "2.00", "+1,136.6%", "900", "–", "–", ""), texts(rows.getLast()));
        assertEquals("UP", ((Cells) rows.getFirst()).opens());
        assertNotEquals(((Cells) rows.getFirst()).cells().get(2).color(), ((Cells) rows.getLast()).cells().get(2).color(), "a halted stock stands out");
    }

    @Test
    void theRowsSayWhenAStockReopens() {
        Halt pause = new Halt(Halt.Phase.HALTED, "Volatility pause", true, NOW.minusSeconds(60), NOW.plusSeconds(240), 0, List.of());
        Halt over = new Halt(Halt.Phase.TRADING, "", false, NOW.minusSeconds(30), null, 0, List.of());
        List<TableCanvas.Row> rows = ScannerTables.halts(List.of(new Halted("A", "A Inc.", pause), new Halted("B", "", over)), NOW);
        assertEquals(List.of("A", "A Inc.", "PAUSED", "Volatility pause", "Reopens in 4:00 or later", "09:59:00"), texts(rows.getFirst()));
        assertEquals(List.of("B", "", "TRADING", "Trading resumed", "", "09:59:30"), texts(rows.getLast()));
    }

    @Test
    void theAlarmRunsOnlyWhenItIsOn() throws Exception {
        int[] rang = {0};
        LadderWindows.Tools tools = new LadderWindows.Tools(null, null, new HaltList(List::<StockHalt>of, null, null), () -> rang[0]++, null);
        LadderWindows.Services services = new LadderWindows.Services(null, null, null, null, null, null, null, List.of(), null, null, null, null, false, tools);
        LadderWindows windows = new LadderWindows(services, new SavedWindows(folder.resolve("windows.json"), "real"));
        windows.nearHalt();
        assertEquals(1, rang[0], "on from the start");
        Fx.run(() -> {
            windows.openScanner(new Stage());
            shown().filter(n -> n instanceof ToggleButton b && b.getText().equals("Halt alarm: on")).map(ToggleButton.class::cast).findFirst().orElseThrow().fire();
            windows.nearHalt();
            Window.getWindows().stream().filter(w -> w instanceof Stage s && "Genesis: Scanner".equals(s.getTitle())).toList().forEach(Window::hide);
            windows.nearHalt();
        });
        assertEquals(1, rang[0]);
    }
}
