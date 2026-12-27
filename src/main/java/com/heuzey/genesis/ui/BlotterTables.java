package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.DayResult;
import com.heuzey.genesis.blotter.Group;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.Instruction;
import com.heuzey.genesis.ui.TableCanvas.Cell;
import com.heuzey.genesis.ui.TableCanvas.Cells;
import com.heuzey.genesis.ui.TableCanvas.Column;
import com.heuzey.genesis.ui.TableCanvas.Heading;
import com.heuzey.genesis.ui.TableCanvas.Row;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** What the two tables of the blotter say. */
final class BlotterTables {

    static final List<Column> ORDERS = List.of(new Column("TIME (ET)", false, 100, 92), new Column("SYMBOL", false, 80, 68),
            new Column("SIDE", false, 80, 70), new Column("FILLED", true, 130, 96), new Column("TYPE", false, 100, 70),
            new Column("PRICE", true, 100, 84), new Column("AVG FILL", true, 100, 84), new Column("STATUS", false, 220, 190));
    static final List<Column> RESULTS = List.of(new Column("SYMBOL", false, 100, 76), new Column("TRADES", true, 80, 72),
            new Column("BOUGHT", true, 90, 76), new Column("SOLD", true, 90, 76), new Column("POSITION", true, 95, 84),
            new Column("REALIZED", true, 120, 104), new Column("OPEN", true, 120, 104), new Column("DAY P/L", true, 130, 104));
    /** Only where there is a real account. */
    static final Column BY_BROKER = new Column("PER SCHWAB", true, 120, 98);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(FeedInfo.MARKET);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(FeedInfo.MARKET);
    private static final Comparator<Entry> NEWEST_FIRST = Comparator.comparing(Entry::latest, Comparator.nullsFirst(Comparator.<Instant>naturalOrder())).reversed();

    private BlotterTables() {
    }

    /**
     * @param closed    the groups of which only the heading shows
     * @param canCancel whether active orders get a Cancel button
     */
    static List<Row> orders(AccountDay day, Set<Group> closed, boolean canCancel) {
        Map<Group, List<Entry>> groups = day.orders().stream().sorted(NEWEST_FIRST).collect(Collectors.groupingBy(Group::of));
        List<Row> rows = new ArrayList<>();
        for (Group g : Group.values()) {
            List<Entry> all = groups.getOrDefault(g, List.of());
            rows.add(new Heading(g, g.title() + "   " + all.size(), !closed.contains(g)));
            if (!closed.contains(g)) {
                all.forEach(e -> rows.add(order(e, day.date(), canCancel && g == Group.ACTIVE)));
            }
        }
        return rows;
    }

    private static Row order(Entry e, LocalDate today, boolean canCancel) {
        Instant at = e.latest();
        String time = at == null ? "–" : AccountDay.isOn(at, today) ? TIME.format(at) : DAY.format(at);
        Instruction side = Instruction.parse(e.instruction());
        BigDecimal average = e.average();
        return new Cells(List.of(Cell.of(time), Cell.of(e.symbol()),
                new Cell(side == null ? e.instruction() : side.label(), e.isBuy() ? TableCanvas.GREEN : TableCanvas.RED),
                Cell.of(Look.shares(e.filled()) + " / " + Look.shares(e.ordered())), Cell.of(e.type() + (e.extended() ? " EXT" : "")),
                e.price() == 0 ? Cell.muted("–") : Cell.of(Px.format(e.price())), average == null ? Cell.muted("–") : Cell.of(price(average)),
                Cell.muted(status(e))), canCancel ? e.id() : null);
    }

    private static String status(Entry e) {
        boolean some = e.filled().signum() > 0;
        return switch (e.status()) {
            case WORKING -> some ? "Partly filled" : "Working";
            case FILLED -> "Filled";
            case CANCELLED -> some ? "Rest cancelled" : "Cancelled";
            case REPLACED -> some ? "Rest replaced" : "Replaced";
            case EXPIRED -> some ? "Rest expired" : "Expired";
            case REJECTED -> e.reason().isEmpty() ? "Rejected" : "Rejected: " + e.reason();
            case UNKNOWN -> "Unknown";
        };
    }

    /** Cents, and more digits only if there are any. */
    private static String price(BigDecimal p) {
        BigDecimal s = p.stripTrailingZeros();
        return s.setScale(Math.max(2, s.scale()), RoundingMode.UNNECESSARY).toPlainString();
    }

    /** @param byBroker with a column for the broker's own number */
    static List<Row> results(List<DayResult> results, boolean byBroker) {
        List<Row> rows = new ArrayList<>();
        for (DayResult r : results) {
            List<Cell> cells = new ArrayList<>(List.of(Cell.of(r.symbol()), Cell.of(String.valueOf(r.trades())), Cell.of(Look.shares(r.bought())),
                    Cell.of(Look.shares(r.sold())), r.position().signum() == 0 ? Cell.muted("0") : Cell.of(Look.shares(r.position())),
                    Cell.money(r.realized()), Cell.money(r.open()), Cell.money(r.total())));
            if (byBroker) {
                cells.add(r.byBroker() == null ? Cell.muted("–") : Cell.muted(Look.money(r.byBroker())));
            }
            rows.add(new Cells(cells));
        }
        return rows;
    }

    /** The last row. Null without any results. */
    static Cells total(List<DayResult> results, boolean byBroker) {
        if (results.isEmpty()) {
            return null;
        }
        List<Cell> cells = new ArrayList<>(List.of(Cell.of("Total"), Cell.of(String.valueOf(results.stream().mapToInt(DayResult::trades).sum())),
                Cell.of(""), Cell.of(""), Cell.of(""), Cell.money(sum(results, DayResult::realized)), Cell.money(sum(results, DayResult::open)),
                Cell.money(sum(results, DayResult::total))));
        if (byBroker) {
            // Schwab may leave out what was closed, and then the sum would say nothing.
            BigDecimal sum = results.stream().allMatch(r -> r.byBroker() != null) ? sum(results, DayResult::byBroker) : null;
            cells.add(Cell.muted(sum == null ? "–" : Look.money(sum)));
        }
        return new Cells(cells);
    }

    /** Of those that are known, or null if none is. */
    private static BigDecimal sum(List<DayResult> results, Function<DayResult, BigDecimal> part) {
        return results.stream().map(part).filter(Objects::nonNull).reduce(BigDecimal::add).orElse(null);
    }

    /** What the total leaves out, or empty. */
    static String missing(List<DayResult> results) {
        List<String> without = results.stream().filter(r -> r.total() == null).map(DayResult::symbol).toList();
        return without.isEmpty() ? "" : "The total is without " + String.join(", ", without) + ": a price is missing";
    }
}
