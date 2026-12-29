package com.heuzey.genesis.databento;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Turns the records of one connection into feed events. At first the last day comes again in seconds, mixed with what
 * happens now. Nothing of that is told before all of it is there, because old quotes look just like live ones.
 */
final class Decoder {

    /** The best quote of one exchange. */
    private static final class Venue {
        private long since;
        private FeedEvent.VenueQuote quote;
    }

    /** Something about halts, which come in several schemas and so out of order at first. */
    private record Note(Instant at, Runnable tell) {
    }

    /** The two feeds themselves, for what is about the whole market. */
    private static final int FIRST_FEED = 134;
    private static final int LAST_FEED = 135;
    private static final int FIRST_VENUE = 111;
    /** By Databento's numbers, which begin with 111. */
    private static final String[] VENUES = {"XASE", "XBOS", "XCIS", "TXSE", "24EQ", "EPRL", "XISX", "EDGA", "EDGX", "LTSE", "XCHI", "XNYS",
            "ARCX", "XNAS", "MEMX", "IEXG", "XPSX", "BATY", "BATS", "FINN", "FINY", "FINC", "XADF"};
    /** Both feeds forget all quotes between two trading days. After that nothing from before counts. */
    private static final LocalTime NEW_DAY = LocalTime.of(20, 55);
    /** In case the message that says so is missing. In seconds. */
    private static final int LONGEST_REPLAY = 10;

    private final String symbol;
    private final HaltTracker halts;
    private final Consumer<FeedEvent> events;
    private final Instant began;
    private final Instant day;

    private final Map<Integer, Venue> venues = new HashMap<>();
    private List<Note> notes = new ArrayList<>();
    private int replayed;
    private boolean caughtUp;

    // The two price limits, and the three prices of an auction, come one by one with the same time.
    private Instant limitsAt = Instant.EPOCH;
    private long up;
    private long down;
    private Instant collarAt = Instant.EPOCH;
    private long reference;
    private long high;
    private long low;

    Decoder(String symbol, HaltTracker halts, Consumer<FeedEvent> events, Instant began) {
        this.symbol = symbol;
        this.halts = halts;
        this.events = events;
        this.began = began;
        ZonedDateTime now = began.atZone(FeedInfo.MARKET);
        ZonedDateTime reset = now.with(NEW_DAY);
        day = (reset.isAfter(now) ? reset.minusDays(1) : reset).toInstant();
    }

    boolean isCaughtUp() {
        return caughtUp;
    }

    void on(DbnRecord r, Arrival at) {
        if (r.isTradeAmongQuotes()) {
            return;
        }
        switch (r.type()) {
            case DbnRecord.TRADE -> trade(r, at);
            case DbnRecord.MARKET_QUOTE -> events.accept(new FeedEvent.Quote(symbol, decimal(r.price(48)), decimal(r.price(56)), r.u32(64), r.u32(68), r.happened(), at));
            case DbnRecord.VENUE_QUOTE, DbnRecord.VENUE_SECOND, DbnRecord.VENUE_MINUTE -> venue(r, at);
            case DbnRecord.STATUS -> status(r);
            case DbnRecord.STATISTIC -> statistic(r);
            case DbnRecord.SYSTEM -> replayed += r.u8(r.length() - 1) == DatabentoStream.REPLAYED_ALL ? 1 : 0;
            default -> {
                // Nothing that is shown.
            }
        }
        if (!caughtUp && (replayed == DatabentoStream.REPLAYED.size() || at.wall().isAfter(began.plusSeconds(LONGEST_REPLAY)))) {
            catchUp();
        }
    }

    /** Tells what the past has left. */
    void catchUp() {
        caughtUp = true;
        venues.values().forEach(v -> events.accept(v.quote));
        notes.sort(Comparator.comparing(Note::at));
        notes.forEach(n -> n.tell.run());
        notes = null;
        if (halts.halt() != null) {
            events.accept(new FeedEvent.HaltChange(symbol, halts.halt()));
        }
    }

    private void trade(DbnRecord r, Arrival at) {
        long shares = r.u32(24);
        int conditions = r.i32(44);
        if (shares > 0) {
            // Databento cuts off parts of a share, so trades of less than one have none left.
            events.accept(new FeedEvent.Trade(symbol, 0, venue(r.publisher()), decimal(r.price(16)), BigDecimal.valueOf(shares), r.happened(), at,
                    Conditions.setsLast(conditions)));
        }
        if (caughtUp && Conditions.isNew(conditions) && halts.traded(r.happened())) {
            events.accept(new FeedEvent.HaltChange(symbol, halts.halt()));
        }
    }

    private void venue(DbnRecord r, Arrival at) {
        long received = r.i64(32);
        Venue v = venues.computeIfAbsent(r.publisher(), p -> new Venue());
        if (received < v.since || r.time(32).isBefore(day)) {
            // The minutes and seconds come from the past, and may be older than what is already known.
            if (v.quote == null) {
                venues.remove(r.publisher());
            }
            return;
        }
        long bid = Conditions.hasBid(r.u32(72)) ? r.px(48) : 0;
        long ask = Conditions.hasAsk(r.u32(76)) ? r.px(56) : 0;
        FeedEvent.VenueQuote old = v.quote;
        v.since = received;
        v.quote = new FeedEvent.VenueQuote(symbol, venue(r.publisher()), bid, bid == 0 ? 0 : r.u32(64), ask, ask == 0 ? 0 : r.u32(68), at);
        if (caughtUp && (old == null || old.bid() != bid || old.ask() != ask || old.bidSize() != v.quote.bidSize() || old.askSize() != v.quote.askSize())) {
            events.accept(v.quote);
        }
    }

    static String venue(int publisher) {
        int index = publisher - FIRST_VENUE;
        return index >= 0 && index < VENUES.length ? VENUES[index] : "V" + publisher;
    }

    /** Billionths of a dollar with four digits, or more only if it has them. Null for no price. */
    static BigDecimal decimal(long price) {
        return price == 0 ? null : price % 100_000 == 0 ? BigDecimal.valueOf(price / 100_000, 4) : BigDecimal.valueOf(price, 9).stripTrailingZeros();
    }

    // Halts

    private void note(Instant at, HaltChange change) {
        if (caughtUp) {
            if (change.applies()) {
                events.accept(new FeedEvent.HaltChange(symbol, halts.halt()));
            }
        } else {
            notes.add(new Note(at, change::applies));
        }
    }

    /** Tells the tracker, and returns whether that changed anything. */
    @FunctionalInterface
    private interface HaltChange {
        boolean applies();
    }

    private void status(DbnRecord r) {
        if (!isWholeMarket(r.publisher())) {
            // One exchange stopped, and the stock goes on trading at the others.
            return;
        }
        int action = r.u16(24);
        int reason = r.u16(26);
        Instant at = r.happened();
        boolean volatility = reason == 50;
        String text = reason(reason);
        switch (action) {
            case 3 -> note(at, () -> halts.quoting(text, at));
            case 7 -> note(at, () -> halts.trading(at));
            case 8, 9, 10 -> note(at, () -> halts.halted(text, volatility, at));
            default -> {
                // Such as the short sale restriction, which Schwab's data shows already.
            }
        }
    }

    static boolean isWholeMarket(int publisher) {
        return publisher >= FIRST_FEED && publisher <= LAST_FEED;
    }

    private static String reason(int code) {
        return switch (code) {
            case 10, 11 -> "Halted by the exchange";
            case 12, 13 -> "The company has not filed its reports";
            case 14 -> "Suspended by the SEC";
            case 15, 110 -> "New listing, not trading yet";
            case 30 -> "News pending";
            case 31 -> "News released";
            case 32 -> "News released, reopening is set";
            case 33 -> "No news is coming";
            case 40 -> "Order imbalance";
            case 50 -> "Volatility pause";
            case 60 -> "Technical trouble at the exchange";
            case 70 -> "The exchange asked the company for information";
            case 80 -> "The merger is effective";
            case 100 -> "Corporate action";
            case 120 -> "Market-wide halt, level 1";
            case 121 -> "Market-wide halt, level 2";
            case 122 -> "Market-wide halt, level 3";
            case 123 -> "Market-wide halt goes on";
            default -> "";
        };
    }

    private void statistic(DbnRecord r) {
        if (r.length() < 80) {
            // The older layout, which this data does not have.
            return;
        }
        Instant at = r.happened();
        long price = r.px(32);
        switch (r.u16(56)) {
            case 17 -> limits(at, () -> up = price);
            case 18 -> limits(at, () -> down = price);
            case 24 -> collar(at, () -> reference = price);
            case 25 -> collar(at, () -> high = price);
            case 26 -> collar(at, () -> low = price);
            default -> {
                // Such as the opening price or the day's volume.
            }
        }
    }

    private void limits(Instant at, Runnable set) {
        if (!at.equals(limitsAt)) {
            up = 0;
            down = 0;
            limitsAt = at;
        }
        set.run();
        long newUp = up;
        long newDown = down;
        if (newUp > 0 && newDown > 0) {
            note(at, () -> halts.limits(newUp, newDown));
        }
    }

    private void collar(Instant at, Runnable set) {
        if (!at.equals(collarAt)) {
            reference = 0;
            high = 0;
            low = 0;
            collarAt = at;
        }
        set.run();
        long newReference = reference;
        long newHigh = high;
        long newLow = low;
        if (newReference > 0 && newHigh > 0 && newLow > 0) {
            note(at, () -> halts.collar(newReference, newLow, newHigh, at));
        }
    }
}
