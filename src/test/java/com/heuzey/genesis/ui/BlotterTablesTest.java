package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.DayResult;
import com.heuzey.genesis.blotter.Group;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Execution;
import com.heuzey.genesis.feed.AccountDay.Status;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.ui.TableCanvas.Cell;
import com.heuzey.genesis.ui.TableCanvas.Cells;
import com.heuzey.genesis.ui.TableCanvas.Heading;
import com.heuzey.genesis.ui.TableCanvas.Row;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlotterTablesTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(int day, int hour) {
        return LocalDate.of(2026, 12, day).atTime(hour, 5, 9).atZone(FeedInfo.MARKET).toInstant();
    }

    private static String line(Row row) {
        return switch (row) {
            case Heading h -> (h.open() ? "- " : "+ ") + h.text();
            case Cells c -> String.join("|", c.cells().stream().map(Cell::text).toList());
        };
    }

    @Test
    void ordersAreGroupedWithTheNewestFirst() {
        List<Entry> all = List.of(
                new Entry("1", "OLD", "SELL", "LMT GTC", 125_000, false, n("100"), n("0"), List.of(), Status.WORKING, at(21, 10), null, ""),
                new Entry("2", "AAA", "BUY", "LMT", 100_500, true, n("1500"), n("300"), List.of(new Execution(n("300"), n("10.0475"), at(23, 9))), Status.WORKING, at(23, 9), null, ""),
                new Entry("3", "BBB", "SELL_SHORT", "MKT", 0, false, n("100"), n("100"), List.of(new Execution(n("100"), n("20"), at(23, 11))), Status.FILLED, at(23, 8), at(23, 11), ""),
                new Entry("4", "CCC", "BUY", "LMT", 10_000, false, n("100"), n("40"), List.of(new Execution(n("40"), n("1"), at(23, 12))), Status.CANCELLED, at(23, 8), at(23, 13), ""),
                new Entry("5", "DDD", "BUY", "LMT", 10_000, false, n("100"), n("0"), List.of(), Status.REJECTED, at(23, 8), at(23, 8), "Too little cash"));
        AccountDay day = AccountDay.of(DAY, all, Map.of(), 0);
        assertEquals(List.of("- Active orders   2",
                "09:05:09|AAA|BUY|300 / 1,500|LMT EXT|10.05|10.0475|Partly filled",
                "Dec 21|OLD|SELL|0 / 100|LMT GTC|12.50|–|Working",
                "- Filled orders (trades)   2",
                "12:05:09|CCC|BUY|40 / 100|LMT|1.00|1.00|Rest cancelled",
                "11:05:09|BBB|SHORT|100 / 100|MKT|–|20.00|Filled",
                "- Cancelled and rejected   1",
                "08:05:09|DDD|BUY|0 / 100|LMT|1.00|–|Rejected: Too little cash"), BlotterTables.orders(day, Set.of(), true).stream().map(BlotterTablesTest::line).toList());
        assertEquals(List.of("+ Active orders   2", "+ Filled orders (trades)   2", "+ Cancelled and rejected   1"),
                BlotterTables.orders(day, Set.of(Group.values()), true).stream().map(BlotterTablesTest::line).toList());
    }

    @Test
    void onlyActiveOrdersCanBeCancelled() {
        AccountDay day = AccountDay.of(DAY, List.of(
                new Entry("1", "AAA", "BUY", "LMT", 10_000, false, n("100"), n("40"), List.of(new Execution(n("40"), n("1"), at(23, 9))), Status.WORKING, at(23, 8), null, ""),
                new Entry("2", "AAA", "SELL", "LMT", 10_000, false, n("100"), n("0"), List.of(), Status.UNKNOWN, at(23, 7), null, ""),
                new Entry("3", "AAA", "BUY", "LMT", 10_000, false, n("100"), n("100"), List.of(new Execution(n("100"), n("1"), at(23, 9))), Status.FILLED, at(23, 8), at(23, 9), ""),
                new Entry("4", "AAA", "BUY", "LMT", 10_000, false, n("100"), n("0"), List.of(), Status.CANCELLED, at(23, 8), at(23, 9), "")), Map.of(), 0);
        assertEquals(List.of("1", "2"), cancels(day, true));
        assertEquals(List.of(), cancels(day, false));
        Cells bought = (Cells) BlotterTables.orders(day, Set.of(), true).get(1);
        assertEquals(new Cell("BUY", TableCanvas.GREEN), bought.cells().get(2));
    }

    private static List<String> cancels(AccountDay day, boolean canCancel) {
        return BlotterTables.orders(day, Set.of(), canCancel).stream().filter(r -> r instanceof Cells c && c.cancels() != null).map(r -> ((Cells) r).cancels()).toList();
    }

    @Test
    void theTotalSaysWhatItLeavesOut() {
        List<DayResult> made = List.of(new DayResult("AAA", 2, n("1500"), n("1500"), n("0"), n("1250.504"), n("0"), n("1250.5")),
                new DayResult("BBB", 1, n("0"), n("100"), n("-100"), n("0"), n("-20.5"), null),
                new DayResult("CCC", 1, n("100"), n("0"), n("100"), null, null, null));
        assertEquals(List.of("AAA|2|1,500|1,500|0|+1,250.50|0.00|+1,250.50|+1,250.50", "BBB|1|0|100|-100|0.00|-20.50|-20.50|–", "CCC|1|100|0|100|–|–|–|–"),
                BlotterTables.results(made, true).stream().map(BlotterTablesTest::line).toList());
        assertEquals("Total|4||||+1,250.50|-20.50|+1,230.00|–", line(BlotterTables.total(made, true)));
        assertEquals("Total|2||||+1,250.50|0.00|+1,250.50|+1,250.50", line(BlotterTables.total(made.subList(0, 1), true)));
        assertEquals("The total is without CCC: a price is missing", BlotterTables.missing(made));
        assertEquals("", BlotterTables.missing(made.subList(0, 2)));
        assertEquals(TableCanvas.GREEN, ((Cells) BlotterTables.results(made, false).getFirst()).cells().get(7).color());
        assertEquals(TableCanvas.RED, ((Cells) BlotterTables.results(made, false).get(1)).cells().get(7).color());
        assertEquals(8, ((Cells) BlotterTables.results(made, false).getFirst()).cells().size());
        assertNull(BlotterTables.total(List.of(), true));
    }

    @Test
    void theTotalIsGreenOrRed() {
        List<DayResult> made = List.of(new DayResult("AAA", 2, n("100"), n("100"), n("0"), n("50"), n("-20.5"), null),
                new DayResult("BBB", 2, n("100"), n("100"), n("0"), n("-80"), n("20.5"), null));
        List<Cell> up = BlotterTables.total(made.subList(0, 1), false).cells();
        assertEquals(List.of(new Cell("+50.00", TableCanvas.GREEN), new Cell("-20.50", TableCanvas.RED),
                new Cell("+29.50", TableCanvas.GREEN)), up.subList(5, 8));
        List<Cell> both = BlotterTables.total(made, false).cells();
        assertEquals(List.of(new Cell("-30.00", TableCanvas.RED), Cell.of("0.00"), new Cell("-30.00", TableCanvas.RED)), both.subList(5, 8));
    }
}
