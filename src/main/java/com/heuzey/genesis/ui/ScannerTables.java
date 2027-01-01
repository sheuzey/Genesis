package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.scanner.Halted;
import com.heuzey.genesis.scanner.Mover;
import com.heuzey.genesis.scanner.Runner;
import com.heuzey.genesis.scanner.Runs.Run;
import com.heuzey.genesis.ui.TableCanvas.Cell;
import com.heuzey.genesis.ui.TableCanvas.Cells;
import com.heuzey.genesis.ui.TableCanvas.Column;
import com.heuzey.genesis.ui.TableCanvas.Row;
import javafx.scene.paint.Color;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What the three tables of the scanner say. A click on any row loads its stock. */
final class ScannerTables {

    static final List<Column> RUNNERS = List.of(new Column("SYMBOL", false, 90, 76), new Column("COMPANY", false, 165, 90), new Column("STARTED", false, 112, 98),
            new Column("PRICE", true, 90, 80), new Column("UP NOW", true, 90, 80), new Column("TODAY", true, 105, 96), new Column("SHARES", true, 80, 76),
            new Column("FLOAT", true, 75, 70), new Column("NEWS SINCE THE LAST CLOSE", false, 260, 120));
    static final List<Column> MOVERS = List.of(new Column("SYMBOL", false, 90, 76), new Column("COMPANY", false, 190, 90), new Column("PRICE", true, 95, 84),
            new Column("CHANGE", true, 105, 96), new Column("VOLUME", true, 85, 76), new Column("REL VOL", true, 90, 80), new Column("FLOAT", true, 80, 72),
            new Column("NEWS SINCE THE LAST CLOSE", false, 265, 120));
    static final List<Column> HALTS = List.of(new Column("SYMBOL", false, 90, 76), new Column("COMPANY", false, 190, 90), new Column("STATE", false, 100, 92),
            new Column("REASON", false, 250, 120), new Column("REOPENING", false, 240, 150), new Column("SINCE", false, 130, 90));

    /** How long a stock that just came into the list stands out. */
    private static final Duration NEW = Duration.ofMinutes(1);
    private static final Color JUST_IN = Color.web(Look.KEY_LEVEL);
    private static final Color HALT = Color.web(Look.HALT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(FeedInfo.MARKET);

    private ScannerTables() {
    }

    /** @param halted as for the movers */
    static List<Row> runners(List<Runner> runners, Set<String> halted, Instant now) {
        List<Row> rows = new ArrayList<>();
        for (Runner r : runners) {
            Run run = r.run();
            String rise = percent(run.rise());
            rows.add(new Cells(List.of(new Cell(r.symbol(), run.since().isAfter(now.minus(NEW)) ? JUST_IN : TableCanvas.BRIGHT), Cell.muted(r.listing().name()),
                    Cell.muted(TIME.format(run.since())), price(r.symbol(), run.price(), halted),
                    run.isOn() ? new Cell(rise, TableCanvas.GREEN) : Cell.muted(rise), Double.isNaN(r.change()) ? Cell.muted("–") : change(r.change()),
                    Cell.of(Look.brief(run.shares())), shares(r.free()), Cell.of(r.news() == null ? "" : r.news().title())), null, r.symbol()));
        }
        return rows;
    }

    private static Cell price(String symbol, long price, Set<String> halted) {
        return halted.contains(symbol) ? new Cell(Px.format(price), HALT) : Cell.of(Px.format(price));
    }

    private static Cell change(double percent) {
        return new Cell(percent(percent), percent < 0 ? TableCanvas.RED : TableCanvas.GREEN);
    }

    private static String percent(double n) {
        return String.format(Locale.US, "%+,.1f%%", n);
    }

    private static Cell shares(Long free) {
        return free == null ? Cell.muted("–") : Cell.of(Look.brief(free));
    }

    /** @param halted the stocks that are halted now. Their price is in the color of the halts */
    static List<Row> movers(List<Mover> movers, Set<String> halted, Instant now) {
        List<Row> rows = new ArrayList<>();
        for (Mover m : movers) {
            Color symbol = m.since().isAfter(now.minus(NEW)) ? JUST_IN : TableCanvas.BRIGHT;
            rows.add(new Cells(List.of(new Cell(m.symbol(), symbol), Cell.muted(m.listing().name()),
                    price(m.symbol(), m.traded().price(), halted), change(m.change()),
                    Cell.of(Look.brief(m.traded().volume())), Double.isNaN(m.relative()) ? Cell.muted("–") : Cell.of(times(m.relative())),
                    shares(m.free()), Cell.of(m.news() == null ? "" : m.news().title())), null, m.symbol()));
        }
        return rows;
    }

    /** Such as 0.8x or 120x. */
    static String times(double n) {
        return String.format(Locale.US, n < 99.95 ? "%.1fx" : "%,.0fx", n);
    }

    static List<Row> halts(List<Halted> halts, Instant now) {
        List<Row> rows = new ArrayList<>();
        for (Halted h : halts) {
            Halt halt = h.halt();
            HaltBar.Words w = HaltBar.Words.of(halt, now);
            rows.add(new Cells(List.of(new Cell(h.symbol(), TableCanvas.BRIGHT), Cell.muted(h.name()), new Cell(w.state(), halt.isOn() ? HALT : TableCanvas.GREEN),
                    Cell.of(w.reason()), new Cell(halt.isOn() ? w.when() : "", halt.earliest() == null ? TableCanvas.MUTED : TableCanvas.TEXT),
                    Cell.muted((halt.isOn() ? w.since() : w.when()).replaceFirst("^Since ", ""))), null, h.symbol()));
        }
        return rows;
    }
}
