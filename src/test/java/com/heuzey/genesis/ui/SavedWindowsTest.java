package com.heuzey.genesis.ui;

import com.heuzey.genesis.ui.SavedWindows.Saved;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SavedWindowsTest {

    private static final Rectangle2D MAIN = new Rectangle2D(0, 25, 1500, 900);
    private static final Rectangle2D LEFT = new Rectangle2D(-1920, 0, 1920, 1080);

    @TempDir
    private Path folder;

    private Path file() {
        return folder.resolve("new folder").resolve("windows.json");
    }

    @Test
    void theLastSetComesBackInOrder() {
        List<Saved> windows = List.of(new Saved(10, 30, 900, 700, 0.55, "AAPL"), new Saved(-800, 40, 660, 560, 0.7, null));
        new SavedWindows(file(), "real").save(windows);
        assertEquals(windows, new SavedWindows(file(), "real").load());
        new SavedWindows(file(), "real").save(windows.subList(0, 1));
        assertEquals(windows.subList(0, 1), new SavedWindows(file(), "real").load());
    }

    @Test
    void practiceWindowsAreKeptApart() {
        Saved a = new Saved(1, 30, 900, 700, 0.5, "AAPL");
        Saved b = new Saved(2, 30, 900, 700, 0.5, "DEMO");
        new SavedWindows(file(), "real").save(List.of(a));
        new SavedWindows(file(), "replay").save(List.of(b));
        assertEquals(List.of(a), new SavedWindows(file(), "real").load());
        assertEquals(List.of(b), new SavedWindows(file(), "replay").load());
    }

    @Test
    void aMissingOrDamagedFileCostsOnlyTheLayout() throws Exception {
        SavedWindows s = new SavedWindows(file(), "real");
        assertEquals(List.of(), s.load());
        Files.createDirectories(file().getParent());
        for (String text : List.of("", "{\"real\":[{\"x\":", "[]", "{\"real\":7}", "{\"real\":[{\"x\":1},3]}",
                "{\"real\":[{\"x\":1,\"y\":1,\"width\":900,\"height\":700,\"divider\":7}]}")) {
            Files.writeString(file(), text);
            assertEquals(List.of(), s.load(), text);
        }
        s.save(List.of(new Saved(1, 30, 900, 700, 0.5, "AAPL")));
        assertEquals(1, s.load().size());
    }

    @Test
    void aWindowOnAScreenStaysExactlyThere() {
        Saved right = new Saved(700, 60, 900, 700, 0.5, "A");
        Saved left = new Saved(-1500, 60, 900, 700, 0.5, "A");
        assertEquals(right, SavedWindows.onScreen(right, List.of(MAIN, LEFT)));
        assertEquals(left, SavedWindows.onScreen(left, List.of(MAIN, LEFT)));
    }

    @Test
    void aWindowOnAMissingScreenMovesToTheMainOne() {
        assertEquals(new Saved(300, 125, 900, 700, 0.5, "A"),
                SavedWindows.onScreen(new Saved(-1500, 60, 900, 700, 0.5, "A"), List.of(MAIN)));
        assertEquals(new Saved(0, 25, 1500, 900, 0.5, "A"),
                SavedWindows.onScreen(new Saved(0, 5000, 4000, 3000, 0.5, "A"), List.of(MAIN)));
    }
}
