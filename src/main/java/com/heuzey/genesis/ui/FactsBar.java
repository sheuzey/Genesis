package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.facts.Dilution;
import com.heuzey.genesis.facts.Dilution.Reason;
import com.heuzey.genesis.facts.Dilution.Weight;
import com.heuzey.genesis.facts.Shares;
import com.heuzey.genesis.facts.Shorts;
import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.facts.Splits;
import com.heuzey.genesis.facts.StockFacts;
import com.heuzey.genesis.facts.StockFacts.Fact;
import com.heuzey.genesis.facts.StockFacts.State;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent.Limits;
import com.heuzey.genesis.feed.Px;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * What matters about the stock beside its price, above the ladder. Every part has a fixed size, so its height depends on the
 * width alone and the ladder never moves because of it.
 */
final class FactsBar {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US);
    /** A reverse split is news for this long, in days. */
    private static final int RECENT = 30;
    private static final String NO_ALL_CLEAR = "Not every sale of shares shows up here, so no sign does not mean that there is no risk.";

    private static final class Cell extends VBox {
        private final Label value = new Label();
        private final Tooltip tip = new Tooltip();
        private String color = "";
        private String shade = "";

        Cell(String name, double width) {
            super(1);
            Label label = new Label(name);
            label.setStyle("-fx-font-size: 9; -fx-font-weight: bold; " + Look.textFill(Look.MUTED));
            getChildren().addAll(label, value);
            setMinWidth(width);
            setPrefWidth(width);
            setMaxWidth(width);
            Look.fixHeight(this, 28);
            tip.setWrapText(true);
            tip.setMaxWidth(440);
            Tooltip.install(this, tip);
        }

        /** Cheap if nothing changed. */
        void show(String text, String newColor, String newShade, String help) {
            if (!text.equals(value.getText())) {
                value.setText(text);
            }
            if (!newColor.equals(color) || !newShade.equals(shade)) {
                color = newColor;
                shade = newShade;
                value.setStyle("-fx-font-family: Menlo; -fx-font-size: 12; " + Look.textFill(color)
                        + (shade.isEmpty() ? "" : "-fx-background-color: " + shade + "; -fx-background-radius: 3;"));
            }
            if (!help.equals(tip.getText())) {
                tip.setText(help);
            }
        }

        void show(String text, String newColor, String help) {
            show(text, newColor, "", help);
        }

        void unknown(String help) {
            show("–", Look.MUTED, help);
        }
    }

    private final Cell free = new Cell("FLOAT", 58);
    private final Cell change = new Cell("CHANGE", 74);
    private final Cell volume = new Cell("REL VOL", 54);
    private final Cell shorts = new Cell("SHORT", 50);
    private final Cell split = new Cell("REV SPLIT", 92);
    private final Cell halts = new Cell("HALTS AT", 104);
    private final Cell dilution = new Cell("DILUTION", 104);
    private final FlowBar bar = new FlowBar(10, new Insets(4, 14, 4, 14)).left(free, change, volume, shorts, split, halts, dilution);
    private final StockFacts facts;
    private final Consumer<URI> browser;
    private List<Reason> reasons = List.of();

    /** @param browser opens a filing */
    FactsBar(StockFacts facts, Consumer<URI> browser) {
        this.facts = facts;
        this.browser = browser;
        bar.setStyle("-fx-border-color: " + Look.LINE + " transparent transparent transparent;");
        dilution.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && !reasons.isEmpty()) {
                menu().show(dilution, e.getScreenX(), e.getScreenY());
            }
        });
    }

    FlowBar view() {
        return bar;
    }

    /** One line for each sign. A click on it opens the filing. */
    private ContextMenu menu() {
        ContextMenu menu = new ContextMenu();
        for (Reason r : reasons) {
            MenuItem item = new MenuItem(SHORT_DAY.format(r.date()) + "  " + r.brief() + (r.document() == null ? "" : ": open the filing"));
            item.setDisable(r.document() == null);
            item.setOnAction(e -> browser.accept(r.document()));
            menu.getItems().add(item);
        }
        return menu;
    }

    /**
     * @param symbol null for none
     * @param top    the newest quote, or null
     * @param usual  the shares of a usual day, or 0
     * @param limits at which prices it halts, or null if nobody said
     * @param near   whether it is close to one of them
     */
    void show(String symbol, Top top, KeyLevels levels, long usual, Limits limits, boolean near) {
        if (symbol == null) {
            reasons = List.of();
            List.of(free, change, volume, shorts, split, halts, dilution).forEach(c -> c.unknown(""));
            return;
        }
        LocalDate today = LocalDate.now();
        Fact<Shares> has = facts.shares(symbol);
        Fact<Splits> splits = facts.splits(symbol);
        floats(has, splits.value(), today);
        change(top, levels.closeBefore());
        volume(top, usual);
        shorts(facts.shorts(symbol), has.value(), splits.value(), today);
        split(splits, today);
        if (limits == null) {
            halts.unknown("At these prices trading pauses for 5 minutes. The exchanges have not sent any for this stock since Genesis connected, or they do not apply now.");
        } else {
            halts.show(Px.format(limits.down()) + "–" + Px.format(limits.up()), near ? Look.HALT : Look.TEXT, near ? Look.HALT_SHADE : "",
                    "Trading pauses for 5 minutes if the price stays at " + Px.format(limits.down()) + " or " + Px.format(limits.up()) + " for 15 seconds. They follow the price.");
        }
        dilution(facts.dilution(symbol));
    }

    private static String problem(Fact<?> fact) {
        return fact.problem().isEmpty() ? "" : "\n" + fact.problem();
    }

    /** Says why a number is missing. */
    private static void missing(Cell cell, Fact<?> fact, String what, String toDo) {
        switch (fact.state()) {
            case LOADING -> cell.show("…", Look.MUTED, what);
            case UNUSED -> cell.show(toDo, Look.MUTED, what + problem(fact));
            case FAILED -> cell.show("?", Look.AMBER, what + "\nIt could not be read: " + fact.problem());
            default -> cell.unknown(what + "\nIt is not known for this stock.");
        }
    }

    private void floats(Fact<Shares> has, Splits splits, LocalDate today) {
        String what = "The shares that anyone can trade, without those of insiders and other long-time holders.";
        if (has.value() == null) {
            missing(free, has, what, "add key");
            return;
        }
        LocalDate asOf = has.value().asOf();
        // The number from before is many times too high then.
        Split split = since(asOf, splits, today);
        boolean isOld = split != null;
        free.show(Look.brief(has.value().free()) + (isOld ? "?" : ""), isOld ? Look.AMBER : Look.TEXT, what + "\nAs of " + DAY.format(asOf) + ": shares sold since then are not in it."
                + (isOld ? "\nIt is from before the reverse split of " + split.label() + " on " + DAY.format(split.date()) + ", so it is probably too high." : "") + problem(has));
    }

    /** The last reverse split if it took effect after this day, or null. */
    private static Split since(LocalDate asOf, Splits splits, LocalDate today) {
        return splits == null ? null : splits.between(asOf, today);
    }

    private void change(Top top, long before) {
        String what = "Since the closing price of the day before";
        if (top == null || top.last() <= 0 || before <= 0) {
            change.unknown(what + ".");
            return;
        }
        double percent = 100.0 * (top.last() - before) / before;
        change.show(String.format(Locale.US, Math.abs(percent) < 999.95 ? "%+.1f%%" : "%+,.0f%%", percent), percent > 0.04 ? Look.GOOD : percent < -0.04 ? Look.BAD : Look.TEXT,
                what + ", " + Px.format(before) + ".");
    }

    private void volume(Top top, long usual) {
        String what = "Today's shares so far, compared with a whole usual day: the average of the last 20.";
        if (top == null || top.volume() <= 0 || usual <= 0) {
            volume.unknown(what);
            return;
        }
        volume.show(ScannerTables.times((double) top.volume() / usual), Look.TEXT,
                what + "\n" + Look.brief(top.volume()) + " shares today, and usually " + Look.brief(usual) + ".");
    }

    private void shorts(Fact<Shorts> fact, Shares has, Splits splits, LocalDate today) {
        String what = "The shares that are sold short. Brokers report them twice a month, so this can be weeks old.";
        Shorts s = fact.value();
        if (s == null) {
            missing(shorts, fact, what, "add key");
            return;
        }
        String days = s.daysToCover() == null ? "" : " It would take " + s.daysToCover().setScale(1, RoundingMode.HALF_UP) + " usual days of trading to buy them back.";
        // Shares from before a reverse split are many times too many, and so would be their part of a float from after it.
        Split split = since(s.asOf(), splits, today);
        Split between = has == null || splits == null ? null : s.asOf().isBefore(has.asOf()) ? splits.between(s.asOf(), has.asOf()) : splits.between(has.asOf(), s.asOf());
        if (split != null && (has == null || between != null)) {
            shorts.show(Look.brief(s.shares()) + "?", Look.AMBER, what + "\n" + Look.brief(s.shares()) + " on " + DAY.format(s.asOf()) + "." + days
                    + "\nIt is from before the reverse split of " + split.label() + " on " + DAY.format(split.date()) + ", so it is probably too high." + problem(fact));
            return;
        }
        if (between != null) {
            shorts.show(Look.brief(s.shares()), Look.TEXT, what + "\n" + Look.brief(s.shares()) + " on " + DAY.format(s.asOf()) + "." + days
                    + "\nWhich part of the float that is, is not known: the float is from before the reverse split of " + between.label() + " on " + DAY.format(between.date()) + "." + problem(fact));
            return;
        }
        String part = has == null ? null : BigDecimal.valueOf(s.shares()).movePointRight(2).divide(BigDecimal.valueOf(has.free()), 1, RoundingMode.HALF_UP) + "%";
        shorts.show(part == null ? Look.brief(s.shares()) : part, Look.TEXT, what + "\n" + Look.brief(s.shares()) + " on " + DAY.format(s.asOf())
                + (part == null ? "." : ", or " + part + " of the float.") + days + problem(fact));
    }

    private void split(Fact<Splits> fact, LocalDate today) {
        String what = "Companies join several shares into one to get a low price up, and often sell new shares soon after.";
        Splits all = fact.value();
        if (all == null) {
            if (fact.state() == State.NOTHING) {
                split.show("none", Look.MUTED, what + "\nNone is known since 2016.");
            } else {
                missing(split, fact, what, "add keys");
            }
            return;
        }
        Split next = all.next(today);
        Split last = all.last(today);
        boolean isAhead = next != null;
        Split s = isAhead ? next : last;
        boolean isRecent = isAhead || s.date().isAfter(today.minusDays(RECENT));
        boolean isThisYear = s.date().isAfter(today.minusMonths(11));
        split.show(s.label() + " " + (isThisYear ? SHORT_DAY : MONTH).format(s.date()), isRecent ? Look.AMBER : Look.TEXT,
                what + "\n" + s.label() + (isAhead ? " takes effect on " : " on ") + DAY.format(s.date()) + "."
                + (isAhead && last != null ? "\nThe last one was " + last.label() + " on " + DAY.format(last.date()) + "." : "") + problem(fact));
    }

    private void dilution(Fact<Dilution> fact) {
        String what = "Signs in the company's filings with the SEC that it sells new shares, or may do so soon.";
        Dilution d = fact.value();
        reasons = d == null ? List.of() : d.reasons();
        dilution.setCursor(reasons.isEmpty() ? Cursor.DEFAULT : Cursor.HAND);
        if (d == null) {
            missing(dilution, fact, what, "add email");
            return;
        }
        Reason worst = d.worst();
        if (worst == null) {
            dilution.show("no sign", Look.MUTED, what + "\nNone was found. " + NO_ALL_CLEAR + problem(fact));
            return;
        }
        StringBuilder all = new StringBuilder(what);
        reasons.forEach(r -> all.append("\n\n").append(r.brief()).append(": ").append(r.text()).append('.'));
        if (!d.missing().isEmpty()) {
            all.append("\n\n").append(d.missing()).append('.');
        }
        boolean isHigh = worst.weight() == Weight.HIGH;
        dilution.show(worst.brief() + (reasons.size() > 1 ? " +" + (reasons.size() - 1) : ""), isHigh ? Look.BAD : Look.AMBER, isHigh ? Look.BAD_SHADE : Look.AMBER_SHADE,
                all + "\n\nClick to open a filing. " + NO_ALL_CLEAR + problem(fact));
    }
}
