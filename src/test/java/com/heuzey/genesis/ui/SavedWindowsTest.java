package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.Group;
import com.heuzey.genesis.chart.ChartSetup;
import com.heuzey.genesis.chart.Dock;
import com.heuzey.genesis.chart.NewsSetup;
import com.heuzey.genesis.chart.PaneSetup;
import com.heuzey.genesis.chart.Span;
import com.heuzey.genesis.chart.Study;
import com.heuzey.genesis.chart.Timeframe;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.ui.SavedWindows.Saved;
import com.heuzey.genesis.ui.SavedWindows.Settings;
import com.heuzey.genesis.scanner.ScanFilter;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SavedWindowsTest {

    private static final Rectangle2D MAIN = new Rectangle2D(0, 25, 1500, 900);
    private static final Rectangle2D LEFT = new Rectangle2D(-1920, 0, 1920, 1080);

    private static final List<Rectangle2D> SCREENS = List.of(MAIN, LEFT);
    private static final Dock<PaneSetup> CHARTS = Dock.split(true, List.of(new Dock.Part<>(0.25, new Dock.Leaf<>(ChartSetup.DEFAULT)),
            new Dock.Part<>(0.75, Dock.split(false, List.of(new Dock.Part<>(0.5, chart(Timeframe.DAY, Study.ema(50), Study.VWAP)),
                    new Dock.Part<>(0.25, chart(Timeframe.M5)), new Dock.Part<>(0.25, new Dock.Leaf<>(new NewsSetup(Set.of(Kind.ARTICLE, Kind.MINOR)))))))));

    private static Dock<PaneSetup> chart(Timeframe t, Study... studies) {
        return new Dock.Leaf<>(new ChartSetup(t, List.of(studies)));
    }

    private static Saved saved(double x, double y, double width, double height, double divider, String symbol) {
        return new Saved(x, y, width, height, divider, 0, null, symbol);
    }

    @TempDir
    private Path folder;

    private Path file() {
        return folder.resolve("new folder").resolve("windows.json");
    }

    @Test
    void theLastSetComesBackInOrder() {
        List<Saved> windows = List.of(saved(10, 30, 900, 700, 0.55, "AAPL"), new Saved(-1200, 40, 1100, 700, 0.7, 0.4, CHARTS, null));
        new SavedWindows(file(), "real").save(windows);
        assertEquals(windows, new SavedWindows(file(), "real").load(SCREENS));
        new SavedWindows(file(), "real").save(windows.subList(0, 1));
        assertEquals(windows.subList(0, 1), new SavedWindows(file(), "real").load(SCREENS));
    }

    @Test
    void practiceWindowsAreKeptApart() {
        Saved a = saved(1, 30, 900, 700, 0.5, "AAPL");
        Saved b = saved(2, 30, 900, 700, 0.5, "DEMO");
        new SavedWindows(file(), "real").save(List.of(a));
        new SavedWindows(file(), "replay").save(List.of(b));
        assertEquals(List.of(a), new SavedWindows(file(), "real").load(SCREENS));
        assertEquals(List.of(b), new SavedWindows(file(), "replay").load(SCREENS));
    }

    @Test
    void theScannerIsKeptBesideTheWindows() {
        SavedWindows store = new SavedWindows(file(), "real");
        assertNull(store.scanner());
        SavedScanner s = new SavedScanner(-900, 50, 900, 640, List.of(0.3, 0.7), List.of(0.5, 0.5), List.of(0.25, 0.75), List.of(1.0), new ScanFilter(5_000, 0, 12.5, 2, 0, true, 7.5, 3), false, false, true);
        store.save(s);
        assertEquals(s, new SavedWindows(file(), "real").scanner());
        assertNull(store.blotter());
        assertNull(new SavedWindows(file(), "replay").scanner());
        assertEquals(SavedScanner.MIN_WIDTH, new SavedScanner(-1500, 50, 100, 640, List.of(0.3, 0.7), List.of(), List.of(), List.of(), ScanFilter.USUAL, true, true, true).onScreen(List.of(MAIN)).width());
    }

    @Test
    void theBlotterIsKeptBesideTheWindows() {
        SavedWindows store = new SavedWindows(file(), "real");
        assertNull(store.blotter());
        Saved a = saved(1, 30, 900, 700, 0.5, "AAPL");
        store.save(List.of(a));
        SavedBlotter b = new SavedBlotter(-900, 50, 900, 640, 0.7, List.of(0.25, 0.75), List.of(1.0), Set.of(Group.UNFILLED), true);
        store.save(b);
        assertEquals(List.of(a), store.load(SCREENS));
        store.save(List.of(a, a));
        assertEquals(b, new SavedWindows(file(), "real").blotter());
        assertNull(new SavedWindows(file(), "replay").blotter());
        // The left screen is gone, and it was made too small.
        assertEquals(b, b.onScreen(SCREENS));
        SavedBlotter moved = new SavedBlotter(-1500, 50, 100, 640, 0.7, List.of(), List.of(), Set.of(), true).onScreen(List.of(MAIN));
        assertEquals(SavedBlotter.MIN_WIDTH, moved.width());
        assertEquals((1500 - SavedBlotter.MIN_WIDTH) / 2, moved.x());
    }

    @Test
    void aMissingOrDamagedFileCostsOnlyTheLayout() throws Exception {
        SavedWindows s = new SavedWindows(file(), "real");
        assertEquals(List.of(), s.load(SCREENS));
        Files.createDirectories(file().getParent());
        for (String text : List.of("", "{\"real\":[{\"x\":", "[]", "{\"real\":7}", "{\"real\":[{\"x\":1},3]}",
                "{\"real\":[{\"x\":1,\"y\":1,\"width\":900,\"height\":700,\"divider\":7}]}")) {
            Files.writeString(file(), text);
            assertEquals(List.of(), s.load(SCREENS), text);
        }
        s.save(List.of(saved(1, 30, 900, 700, 0.5, "AAPL")));
        assertEquals(1, s.load(SCREENS).size());
    }

    @Test
    void everythingTheUserSetComesBack() {
        Dock<PaneSetup> charts = new Dock.Leaf<>(new ChartSetup(Timeframe.H1, Map.of(Timeframe.H1, Span.DAYS_180, Timeframe.DAY, Span.ALL), List.of(Study.VOLUME, Study.MACD), 5, 0.3, 0.4));
        Saved s = new Saved(10, 30, 1200, 700, 0.55, 0.4, charts, "AAPL", new Settings(0, 25, 1_500, 7, true, 200, List.of(0.5, 0.3, 0.2)));
        new SavedWindows(file(), "real").save(List.of(s));
        assertEquals(List.of(s), new SavedWindows(file(), "real").load(SCREENS));
    }

    @Test
    void aChartFromBeforeTheVolumeHadItsOwnPlaceKeepsTheHeightOfItsMacd() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"real\":[{\"x\":1,\"y\":60,\"width\":1400,\"height\":700,\"divider\":0.5,\"share\":0.4,"
                + "\"charts\":{\"timeframe\":\"5m\",\"macd\":0.4,\"studies\":[\"Volume\",\"MACD\"]}}]}");
        assertEquals(new Dock.Leaf<>(new ChartSetup(Timeframe.M5, Map.of(), List.of(Study.VOLUME, Study.MACD, Study.PIVOTS), ChartSetup.VWAP_WIDTH, ChartSetup.VOLUME, 0.4)),
                new SavedWindows(file(), "real").load(SCREENS).getFirst().charts());
    }

    @Test
    void aChartFromBeforeThereWerePivotLevelsHasThemUntilTheyAreSwitchedOff() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"real\":[{\"x\":1,\"y\":60,\"width\":1400,\"height\":700,\"divider\":0.5,\"share\":0.4,"
                + "\"charts\":{\"timeframe\":\"5m\",\"studies\":[\"VWAP\"]}}]}");
        SavedWindows store = new SavedWindows(file(), "real");
        Saved read = store.load(SCREENS).getFirst();
        assertEquals(chart(Timeframe.M5, Study.VWAP, Study.PIVOTS), read.charts());
        store.save(List.of(read));
        assertEquals(List.of(read), store.load(SCREENS));
        Saved without = new Saved(read.x(), read.y(), read.width(), read.height(), read.divider(), read.share(), chart(Timeframe.M5, Study.VWAP), read.symbol());
        store.save(List.of(without));
        assertEquals(chart(Timeframe.M5, Study.VWAP), store.load(SCREENS).getFirst().charts());
    }

    @Test
    void aChartOnlyGoesAsFarBackAsItsTimeframeAllows() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"real\":[{\"x\":1,\"y\":60,\"width\":1400,\"height\":700,\"divider\":0.5,\"share\":0.4,"
                + "\"charts\":{\"timeframe\":\"1m\",\"spans\":{\"1m\":\"All\",\"5m\":\"30 days\",\"1D\":\"1 day\"},\"studies\":[]}}]}");
        ChartSetup read = (ChartSetup) new SavedWindows(file(), "real").load(SCREENS).getFirst().charts().items().getFirst();
        assertEquals(Map.of(Timeframe.M5, Span.DAYS_30), read.spans());
        assertEquals(Span.DAYS_5, read.span());
        assertEquals(Span.DAYS_30, read.with(Timeframe.M5).span());
        assertEquals(Span.DAYS_1, read.with(Span.DAYS_1).with(Timeframe.M5).with(Timeframe.M1).span());
    }

    @Test
    void theThicknessOfTheVwapStaysWithinItsLimits() throws Exception {
        Files.createDirectories(file().getParent());
        Map<String, Integer> read = Map.of("1", 1, "9", 9, "0", 1, "50", 9, "\"thick\"", ChartSetup.VWAP_WIDTH);
        for (String written : read.keySet()) {
            Files.writeString(file(), "{\"real\":[{\"x\":1,\"y\":60,\"width\":1400,\"height\":700,\"divider\":0.5,\"share\":0.4,"
                    + "\"charts\":{\"timeframe\":\"5m\",\"vwapWidth\":" + written + ",\"studies\":[\"VWAP\"]}}]}");
            assertEquals(new Dock.Leaf<>(new ChartSetup(Timeframe.M5, List.of(Study.VWAP, Study.PIVOTS)).withVwapWidth(read.get(written))),
                    new SavedWindows(file(), "real").load(SCREENS).getFirst().charts(), written);
        }
    }

    @Test
    void settingsThatAreMissingOrMakeNoSenseGetTheirUsualValues() throws Exception {
        Files.createDirectories(file().getParent());
        String window = "{\"real\":[{\"x\":1,\"y\":60,\"width\":1000,\"height\":700,\"divider\":0.5,\"share\":0%s}]}";
        for (String odd : List.of("", ",\"quantity\":\"many\",\"offset\":-3,\"minimumSize\":-5,\"expanded\":\"x\",\"columns\":9")) {
            Files.writeString(file(), window.formatted(odd));
            assertEquals(Settings.DEFAULT, new SavedWindows(file(), "real").load(SCREENS).getFirst().settings(), odd);
        }
        Files.writeString(file(), window.formatted(",\"quantity\":5000000"));
        assertEquals(999_999, new SavedWindows(file(), "real").load(SCREENS).getFirst().settings().quantity());
    }

    @Test
    void nothingSaysThatOrdersWereReal() throws Exception {
        new SavedWindows(file(), "real").save(List.of(saved(10, 30, 900, 700, 0.55, "AAPL")));
        String text = Files.readString(file()).toLowerCase();
        assertFalse(text.contains("live") || text.contains("auto") || text.contains("mode"), text);
    }

    @Test
    void aWindowFromBeforeThereWereChartsGetsOneAtItsLeft() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"real\":[{\"x\":700,\"y\":60,\"width\":800,\"height\":700,\"divider\":0.5,\"symbol\":\"A\"}]}");
        Saved s = new SavedWindows(file(), "real").load(SCREENS).getFirst();
        assertEquals(new Dock.Leaf<>(ChartSetup.DEFAULT), s.charts());
        // The right edge, and so the ladder, stays where it was.
        assertEquals(1500, s.x() + s.width());
        assertEquals(1440, s.width());
        assertEquals(640.0 / 1440, s.share());
        new SavedWindows(file(), "real").save(List.of(s));
        assertEquals(List.of(s), new SavedWindows(file(), "real").load(SCREENS));
    }

    @Test
    void aChartNeverMakesAWindowWiderThanItsScreen() {
        Saved s = SavedWindows.withChart(saved(100, 60, 1200, 700, 0.5, "A"), SCREENS);
        assertEquals(0, s.x());
        assertEquals(1500, s.width());
        assertEquals(0.35, s.share());
        Saved first = SavedWindows.first(SCREENS);
        assertEquals(first, SavedWindows.onScreen(first, SCREENS));
        assertNotNull(first.charts());
    }

    @Test
    void chartsThatCannotBeReadAreLeftOut() throws Exception {
        Files.createDirectories(file().getParent());
        String window = "{\"real\":[{\"x\":1,\"y\":60,\"width\":1000,\"height\":700,\"divider\":0.5,\"share\":0.4,\"charts\":%s}]}";
        for (String none : List.of("7", "{}", "{\"parts\":[]}", "{\"parts\":[{},7]}")) {
            Files.writeString(file(), window.formatted(none));
            assertNull(new SavedWindows(file(), "real").load(SCREENS).getFirst().charts(), none);
        }
        Files.writeString(file(), window.formatted("{\"parts\":[{},{\"share\":-3,\"timeframe\":\"9m\",\"studies\":[\"MACD\",\"RSI\",3]}]}"));
        assertEquals(chart(Timeframe.M1, Study.MACD, Study.PIVOTS), new SavedWindows(file(), "real").load(SCREENS).getFirst().charts());
    }

    @Test
    void aDamagedFileIsKeptAside() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"real\":[{");
        SavedWindows store = new SavedWindows(file(), "real");
        assertEquals(List.of(), store.load(SCREENS));
        assertEquals("{\"real\":[{", Files.readString(file().resolveSibling(file().getFileName() + ".damaged")));
        assertFalse(Files.exists(file()));
    }

    @Test
    void newsOfAKindFromALaterVersionShowsUp() throws Exception {
        Files.createDirectories(file().getParent());
        String window = "{\"real\":[{\"x\":1,\"y\":60,\"width\":1000,\"height\":700,\"divider\":0.5,\"share\":0.4,\"charts\":%s}]}";
        Files.writeString(file(), window.formatted("{\"news\":true,\"hidden\":[\"MINOR\",\"GONE\"]}"));
        assertEquals(new Dock.Leaf<>(new NewsSetup(Set.of(Kind.ARTICLE, Kind.RELEASE, Kind.FILING))), new SavedWindows(file(), "real").load(SCREENS).getFirst().charts());
        Files.writeString(file(), window.formatted("{\"news\":true}"));
        assertEquals(new Dock.Leaf<>(NewsSetup.DEFAULT), new SavedWindows(file(), "real").load(SCREENS).getFirst().charts());
    }

    @Test
    void aWindowOnAScreenStaysExactlyThere() {
        Saved right = saved(700, 60, 900, 700, 0.5, "A");
        Saved left = saved(-1500, 60, 900, 700, 0.5, "A");
        assertEquals(right, SavedWindows.onScreen(right, List.of(MAIN, LEFT)));
        assertEquals(left, SavedWindows.onScreen(left, List.of(MAIN, LEFT)));
    }

    @Test
    void aWindowOnAMissingScreenMovesToTheMainOne() {
        assertEquals(saved(300, 125, 900, 700, 0.5, "A"),
                SavedWindows.onScreen(saved(-1500, 60, 900, 700, 0.5, "A"), List.of(MAIN)));
        assertEquals(saved(0, 25, 1500, 900, 0.5, "A"),
                SavedWindows.onScreen(saved(0, 5000, 4000, 3000, 0.5, "A"), List.of(MAIN)));
    }
}
