package com.heuzey.genesis.chart;

import com.heuzey.genesis.chart.Drawing.Level;
import com.heuzey.genesis.chart.Drawing.Line;
import com.heuzey.genesis.chart.Drawing.Point;
import com.heuzey.genesis.feed.Bar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

class DrawingsTest {

    private static final Level LEVEL = new Level(1_875_000);
    private static final Line LINE = new Line(new Point(1_767_623_460, 1_800_100), new Point(1_767_709_860, 9_999));

    @TempDir
    Path dir;
    private Path file;

    @BeforeEach
    void start() {
        file = dir.resolve("new folder/drawings.json");
    }

    private static List<Drawing> of(Drawings all, String symbol) {
        return List.copyOf(all.of(symbol).values());
    }

    @Test
    void eachStockKeepsItsOwnBetweenLaunches() {
        Drawings drawings = new Drawings(file, "real");
        drawings.add("AAPL", LEVEL);
        drawings.add("AAPL", LINE);
        drawings.add("BRK/B", new Level(5_000_000_000L));
        assertEquals(3, drawings.version());
        Drawings again = new Drawings(file, "real");
        assertEquals(List.of(LEVEL, LINE), of(again, "AAPL"));
        assertEquals(List.of(new Level(5_000_000_000L)), of(again, "BRK/B"));
        assertEquals(List.of(), of(again, "MSFT"));
        // The simulated market has its own, and neither overwrites the other.
        Drawings replay = new Drawings(file, "replay");
        assertEquals(List.of(), of(replay, "AAPL"));
        replay.add("AAPL", new Level(10_000));
        assertEquals(List.of(LEVEL, LINE), of(new Drawings(file, "real"), "AAPL"));
        assertNull(drawings.problem());
    }

    @Test
    void severalAtOnceAreOneChange() {
        Drawings drawings = new Drawings(file, "real");
        drawings.add("AAPL", LEVEL, new Level(1_900_000));
        assertEquals(1, drawings.version());
        assertEquals(List.of(LEVEL, new Level(1_900_000)), of(new Drawings(file, "real"), "AAPL"));
    }

    @Test
    void changesAndRemovalsAreSavedToo() {
        Drawings drawings = new Drawings(file, "real");
        drawings.add("AAPL", LEVEL);
        drawings.add("AAPL", LINE);
        List<Long> numbers = List.copyOf(drawings.of("AAPL").keySet());
        drawings.replace("AAPL", numbers.getFirst(), new Level(1));
        drawings.remove("AAPL", numbers.getLast());
        long version = drawings.version();
        // It can be gone already, when another window shows the same stock.
        drawings.remove("AAPL", numbers.getLast());
        drawings.replace("AAPL", numbers.getLast(), LINE);
        drawings.remove("MSFT", 1);
        assertEquals(version, drawings.version());
        assertEquals(List.of(new Level(1)), of(new Drawings(file, "real"), "AAPL"));
        drawings.remove("AAPL", numbers.getFirst());
        assertEquals(List.of(), of(new Drawings(file, "real"), "AAPL"));
    }

    @Test
    void severalGoAsOneChange() {
        Drawings drawings = new Drawings(file, "real");
        drawings.add("AAPL", LEVEL, LINE, new Level(1_900_000));
        List<Long> numbers = List.copyOf(drawings.of("AAPL").keySet());
        long version = drawings.version();
        drawings.remove("AAPL", List.of(numbers.get(0), numbers.get(1), 999L), List.of(1_200_300L));
        assertEquals(version + 1, drawings.version());
        Drawings again = new Drawings(file, "real");
        assertEquals(List.of(new Level(1_900_000)), of(again, "AAPL"));
        assertEquals(Set.of(1_200_300L), again.hiddenPivots("AAPL"));
        drawings.remove("AAPL", List.of(999L), List.of(1_200_300L));
        drawings.remove("MSFT", List.of(1L), List.of());
        assertEquals(version + 1, drawings.version(), "nothing was there any more");
    }

    @Test
    void aPivotLevelThatTheUserMovedIsHisOwnAndStaysAwayFromWhereItWas() {
        Drawings drawings = new Drawings(file, "real");
        drawings.movePivot("AAPL", 1_200_300, 1_250_000);
        drawings.add("MSFT", LEVEL);
        Drawings again = new Drawings(file, "real");
        assertEquals(List.of(1_250_000L), again.levels("AAPL"));
        assertEquals(List.of(new Level(1_250_000)), of(again, "AAPL"), "the other one is no drawing");
        assertEquals(Set.of(1_200_300L), again.hiddenPivots("AAPL"));
        assertEquals(Set.of(), again.hiddenPivots("MSFT"));
        // Only the removed one is left in the file.
        again.remove("AAPL", again.of("AAPL").keySet().iterator().next());
        again = new Drawings(file, "real");
        assertEquals(Set.of(1_200_300L), again.hiddenPivots("AAPL"));
        again.showPivots("AAPL");
        long version = again.version();
        again.showPivots("AAPL");
        assertEquals(version, again.version());
        assertEquals(Set.of(), new Drawings(file, "real").hiddenPivots("AAPL"));
        assertEquals(List.of(LEVEL), of(new Drawings(file, "real"), "MSFT"));
    }

    @Test
    void theLadderGetsThePriceLevelsOnly() {
        Drawings drawings = new Drawings(file, "real");
        drawings.add("AAPL", LEVEL);
        drawings.add("AAPL", LINE);
        drawings.add("AAPL", new Level(1_900_000));
        assertEquals(List.of(1_875_000L, 1_900_000L), drawings.levels("AAPL"));
        assertEquals(List.of(), drawings.levels("MSFT"));
    }

    @Test
    void oneColorIsKeptForEverything() throws Exception {
        Drawings drawings = new Drawings(file, "real");
        assertEquals(Drawings.FIRST_COLOR, drawings.color());
        long before = drawings.version();
        drawings.color("#ff8800");
        assertEquals(before + 1, drawings.version(), "so that the charts and ladders draw again");
        drawings.color("#ff8800");
        drawings.color("red");
        assertEquals(before + 1, drawings.version());
        drawings.add("AAPL", LEVEL);
        Drawings replay = new Drawings(file, "replay");
        assertEquals("#ff8800", replay.color());
        assertEquals(List.of(LEVEL), of(new Drawings(file, "real"), "AAPL"));
        Files.writeString(file, "{\"color\": \"url(x)\", \"real\": {\"AAPL\": [{\"level\": 187.5}]}}");
        assertEquals(Drawings.FIRST_COLOR, new Drawings(file, "real").color());
        assertEquals(List.of(LEVEL), of(new Drawings(file, "real"), "AAPL"));
    }

    @Test
    void aDamagedFileIsKeptAside() throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"real\": {\"AAPL\": [{\"lev");
        Drawings drawings = new Drawings(file, "real");
        assertEquals(List.of(), of(drawings, "AAPL"));
        drawings.add("AAPL", LEVEL);
        assertEquals(List.of(LEVEL), of(new Drawings(file, "real"), "AAPL"));
        assertTrue(Files.readString(file.resolveSibling("drawings.json.damaged")).contains("AAPL"));
    }

    @Test
    void whatMakesNoSenseIsLeftOut() throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"real": {"AAPL": [{"level": 0}, {"level": "x"}, {}, {"line": [{"time": "2026-01-05T14:31:00Z", "price": 1}]},
                 {"line": [{"time": "soon", "price": 1}, {"time": "2026-01-05T14:31:00Z", "price": 1}]}, {"level": 187.5}]}}""");
        assertEquals(List.of(LEVEL), of(new Drawings(file, "real"), "AAPL"));
    }

    @Test
    void aFailedSaveIsReported() throws Exception {
        Files.writeString(dir.resolve("blocked"), "");
        Drawings drawings = new Drawings(dir.resolve("blocked/drawings.json"), "real");
        drawings.add("AAPL", LEVEL);
        assertTrue(drawings.problem().startsWith("Your drawings could not be saved"));
        assertEquals(List.of(LEVEL), of(drawings, "AAPL"), "still on the chart");
    }

    // Where a moment is among the candles

    private static List<Bar> bars(String first, int count, long step) {
        long from = Instant.parse(first).getEpochSecond();
        return LongStream.range(0, count).mapToObj(i -> Bar.of(from + i * step, 1, 1, 1, 1, 1)).toList();
    }

    private static long at(String time) {
        return Instant.parse(time).getEpochSecond();
    }

    @Test
    void placesAreCountedInCandles() {
        Timeline t = new Timeline(Timeframe.M5, bars("2026-01-02T20:00:00Z", 12, 300), bars("2026-01-05T14:30:00Z", 3, 300));
        assertEquals(0, t.place(at("2026-01-02T20:00:00Z")));
        assertEquals(1.5, t.place(at("2026-01-02T20:07:30Z")), "in the middle of a candle");
        assertEquals(12, t.place(at("2026-01-05T14:30:00Z")));
        assertEquals(12, t.place(at("2026-01-04T10:00:00Z")), "nothing traded then, so the next one");
        assertEquals(14.8, t.place(at("2026-01-05T14:44:00Z")), 1e-9);
        assertEquals(16, t.place(at("2026-01-05T14:50:00Z")), "still to come");
        assertTrue(t.place(at("2026-01-02T19:00:00Z")) < 0);
        for (double place = -30; place < 40; place += 0.5) {
            assertEquals(place, t.place(t.time(place)), 0.001, "and back");
        }
    }

    @Test
    void aPointIsOnTheSameDayInEveryTimeframe() {
        List<Bar> days = List.of(bars("2026-01-02T05:00:00Z", 1, 1).getFirst(), bars("2026-01-05T05:00:00Z", 1, 1).getFirst());
        Timeline daily = new Timeline(Timeframe.DAY, days, List.of());
        assertEquals(1, daily.place(at("2026-01-05T05:00:00Z")));
        assertEquals(1.5, daily.place(at("2026-01-05T17:00:00Z")), "noon is half way from 4 AM to 8 PM");
        assertEquals(2.5, daily.place(at("2026-01-06T17:00:00Z")));
        for (double place = 0; place < 4; place += 0.25) {
            assertEquals(place, daily.place(daily.time(place)), 0.001);
        }
        // A day begins with its first candle of the morning.
        Timeline minutes = new Timeline(Timeframe.M1, bars("2026-01-02T20:00:00Z", 60, 60), bars("2026-01-05T12:00:00Z", 60, 60));
        assertEquals(60, minutes.place(days.getLast().time()));
        // 36 minutes are 36 candles there and 0.6 of one here, so the line goes up as fast.
        Timeline hours = new Timeline(Timeframe.H1, bars("2026-01-05T12:00:00Z", 8, 3600), List.of());
        assertEquals(0.6, hours.place(at("2026-01-05T16:13:00Z")) - hours.place(at("2026-01-05T15:37:00Z")), 1e-9);
        Timeline none = new Timeline(Timeframe.M1, List.of(), List.of());
        assertEquals(0, none.place(5));
        assertEquals(0, none.time(3));
    }
}
