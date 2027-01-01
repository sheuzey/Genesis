package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeListener;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import static com.heuzey.genesis.feed.FeedInfo.MARKET;

/**
 * The candles of one symbol, for all charts of a window. Days before today come from the price history, once per timeframe
 * and again if a chart goes further back. What that no longer has comes from another source, piece by piece. Today is kept as
 * one-minute candles, whatever the charts show: they too are read at first, and then the live quotes build the newest one
 * until the feed sends that minute in its final form. With live trades of all exchanges those set its prices, and the quotes
 * only add the shares, which they have in full.
 *
 * <p>Feed threads write and the UI thread reads.
 */
public final class Candles implements DepthListener, TradeListener {

    /** Reading today again fills any gap and picks up corrections. All times here are in seconds. */
    private static final long READ_EVERY = 300;
    private static final long RETRY_SOON = 10;
    private static final long RETRY_LATER = 60;
    /** About a month. Relative volume compares with the average of these. */
    public static final int USUAL_DAYS = 20;

    private final String symbol;
    private final PriceHistory history;
    /** For the candles of ten seconds, or null if this feed has no trades for them. */
    private final DayTrades dayTrades;
    private final Clock clock;
    private final Executor background;

    private final Map<Timeframe, List<Bar>> past = new EnumMap<>(Timeframe.class);
    /** From which day on those are read. Older ones can be there, too. */
    private final Map<Timeframe, LocalDate> readFrom = new EnumMap<>(Timeframe.class);
    private final TreeMap<Long, Bar> today = new TreeMap<>();
    private LocalDate day;
    private FeedEvent.State feed = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);
    /** The day's volume in the last quote, or -1 before the first one. */
    private long lastVolume = -1;
    /** Whether the trades themselves come, too. */
    private boolean trades;
    /**
     * Today's minutes from only the trades that count as a last price, as far as all of a minute's trades came. Schwab's have
     * other trades too, such as reports at an average price, and those can be far from the market.
     */
    private final TreeMap<Long, Bar> counted = new TreeMap<>();
    /** The minutes of today that those trades have cut, as they came, in case not all of the trades did. */
    private final Map<Long, Bar> uncut = new HashMap<>();
    /** The minutes of today that the history has in their final form and checked. */
    private final Set<Long> clean = new HashSet<>();
    /** Since when all trades come. */
    private long tradesSince;
    /** The newest minute that is known in its final form. */
    private long finished;
    /** Today's price limits, as far as the exchanges sent them. Oldest first. */
    private final List<Limits> limits = new ArrayList<>();

    /** The timeframes whose earlier days could not be checked, and when to read them again. */
    private final Map<Timeframe, Long> unchecked = new EnumMap<>(Timeframe.class);
    private final Set<Timeframe> reading = EnumSet.noneOf(Timeframe.class);
    /** Those of them that are only read again to check them, so nobody waits for that. */
    private final Set<Timeframe> checking = EnumSet.noneOf(Timeframe.class);
    private final Set<Timeframe> wantOlder = EnumSet.noneOf(Timeframe.class);
    private final Set<Timeframe> readingOlder = EnumSet.noneOf(Timeframe.class);
    /** Where nothing is left to read. */
    private final Set<Timeframe> complete = EnumSet.noneOf(Timeframe.class);
    private String olderFailure;
    private long nextOlder;
    private boolean readingToday;
    /** False until reading today was tried once. Without it a chart would first appear with yesterday at its end. */
    private boolean triedToday;
    private String failure;
    private long nextToday;
    private long nextPast;
    private volatile long version;

    /** @param dayTrades for the candles of ten seconds, or null if this feed has no trades for them */
    public Candles(String symbol, PriceHistory history, DayTrades dayTrades) {
        this(symbol, history, dayTrades, Clock.systemUTC(), task -> Thread.ofVirtual().start(task));
    }

    Candles(String symbol, PriceHistory history, Clock clock, Executor background) {
        this(symbol, history, null, clock, background);
    }

    Candles(String symbol, PriceHistory history, DayTrades dayTrades, Clock clock, Executor background) {
        this.dayTrades = dayTrades;
        this.symbol = symbol;
        this.history = history;
        this.clock = clock;
        this.background = background;
        day = clock.instant().atZone(MARKET).toLocalDate();
    }

    public String symbol() {
        return symbol;
    }

    /** Changes whenever anything here does. */
    public long version() {
        return version + (dayTrades == null ? 0 : dayTrades.version());
    }

    /**
     * Starts whatever has to be read. Call it a few times a second.
     *
     * @param wanted the timeframes on screen, and how far back each goes
     */
    public synchronized void tick(Collection<Map.Entry<Timeframe, Span>> wanted) {
        long now = clock.instant().getEpochSecond();
        LocalDate date = Timeframe.date(now);
        if (!date.equals(day)) {
            day = date;
            past.clear();
            readFrom.clear();
            today.clear();
            counted.clear();
            uncut.clear();
            clean.clear();
            unchecked.clear();
            limits.clear();
            finished = 0;
            reading.clear();
            checking.clear();
            wantOlder.clear();
            readingOlder.clear();
            complete.clear();
            readingToday = false;
            triedToday = false;
            nextToday = 0;
            nextPast = 0;
            version++;
        }
        if (feed.status() != FeedEvent.Status.LIVE) {
            return;
        }
        long midnight = Timeframe.midnight(day);
        if (now >= nextToday && !readingToday) {
            readingToday = true;
            read(date, () -> history.read(symbol, 1, Instant.ofEpochSecond(midnight)), (result, wrong) -> {
                readingToday = false;
                triedToday = true;
                nextToday = now + (result == null || !result.checked() ? RETRY_LATER : READ_EVERY);
                if (result == null) {
                    failure = wrong;
                } else {
                    result.bars().stream().filter(b -> b.time() >= midnight).forEach(b -> keep(b, now, result.checked()));
                }
            });
        }
        Map<Timeframe, LocalDate> first = new EnumMap<>(Timeframe.class);
        wanted.stream().filter(w -> w.getKey() != Timeframe.S10).forEach(w -> first.merge(w.getKey(), w.getValue().reading(date), (a, b) -> a.isBefore(b) ? a : b));
        first.forEach((t, from) -> {
            LocalDate known = readFrom.get(t);
            boolean more = !past.containsKey(t) || t.isIntraday() && from.isBefore(known);
            if (more || now >= unchecked.getOrDefault(t, Long.MAX_VALUE)) {
                if (now >= nextPast && reading.add(t)) {
                    if (!more) {
                        checking.add(t);
                    }
                    readPast(t, more ? from : known, date, now);
                }
            } else if (wantOlder.contains(t) && now >= nextOlder && readingOlder.add(t)) {
                readOlder(t, date, now);
            }
        });
    }

    private void readPast(Timeframe t, LocalDate from, LocalDate date, long now) {
        long midnight = Timeframe.midnight(date);
        read(date, () -> {
            PriceHistory.Read all = t.read(history, symbol, from);
            return new PriceHistory.Read(t.join(all.bars().stream().filter(b -> b.time() < midnight).toList()), all.checked());
        }, (result, wrong) -> {
            reading.remove(t);
            checking.remove(t);
            if (past.containsKey(t)) {
                olderFailure = wrong;
            } else {
                failure = wrong;
            }
            if (result == null) {
                nextPast = now + RETRY_SOON;
                unchecked.computeIfPresent(t, (k, when) -> now + RETRY_LATER);
                return;
            }
            readFrom.put(t, from);
            // A chart asks again if that was not enough.
            wantOlder.remove(t);
            List<Bar> known = past.getOrDefault(t, List.of());
            List<Bar> bars = result.bars();
            if (result.checked()) {
                unchecked.remove(t);
                past.put(t, bars.isEmpty() ? known : Stream.concat(known.subList(0, Timeline.find(known, bars.getFirst().time())).stream(), bars.stream()).toList());
                return;
            }
            // What is known can be checked already, so only what comes before it is new.
            unchecked.put(t, now + RETRY_LATER);
            List<Bar> before = known.isEmpty() ? bars : bars.subList(0, Timeline.find(bars, known.getFirst().time()));
            past.put(t, before.isEmpty() ? known : Stream.concat(before.stream(), known.stream()).toList());
        });
    }

    private void readOlder(Timeframe t, LocalDate date, long now) {
        List<Bar> known = past.get(t);
        long before = known.isEmpty() ? Timeframe.midnight(readFrom.get(t)) : known.getFirst().time();
        read(date, () -> t.join(t.readOlder(history, symbol, before).stream().filter(b -> b.time() < before).toList()), (bars, wrong) -> {
            readingOlder.remove(t);
            olderFailure = wrong;
            if (bars == null) {
                nextOlder = now + RETRY_SOON;
                return;
            }
            // If the chart needs even more, it asks again.
            wantOlder.remove(t);
            if (bars.isEmpty()) {
                complete.add(t);
            } else if (past.get(t) == known) {
                past.put(t, Stream.concat(bars.stream(), known.stream()).toList());
            }
        });
    }

    /** @param use runs with the result, or null and what went wrong, unless a new day has begun */
    private <T> void read(LocalDate date, Callable<T> source, BiConsumer<T, String> use) {
        background.execute(() -> {
            T result = null;
            String wrong = null;
            try {
                result = source.call();
            } catch (Exception e) {
                wrong = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            synchronized (this) {
                if (date.equals(day)) {
                    use.accept(result, wrong);
                    version++;
                }
            }
        });
    }

    /** Takes a minute from the history. The newest one was still going on, so then the one that saw more trades is better. */
    private void keep(Bar bar, long asked, boolean checked) {
        boolean complete = bar.time() + 120 <= asked;
        Bar old = today.get(bar.time());
        if (old == null || (complete ? checked || !clean.contains(bar.time()) : bar.volume() > old.volume())) {
            put(bar);
        }
        if (complete && checked) {
            clean.add(bar.time());
        }
    }

    /** Takes a minute without the prices of trades that do not count, if the others are known. */
    private void put(Bar minute) {
        Bar trades = counted.get(minute.time());
        Bar cut = trades == null ? minute : minute.within(trades);
        today.put(minute.time(), cut);
        if (cut == minute) {
            uncut.remove(minute.time());
        } else {
            uncut.put(minute.time(), minute);
        }
    }

    /** After a break in the trades: what came just before it was not all, and that takes some seconds to notice, or hours if the Mac slept. */
    private void doubtNewestTrades(long now) {
        long newest = counted.isEmpty() ? now : Math.min(now, counted.lastKey());
        Map<Long, Bar> doubtful = counted.tailMap(Timeframe.M1.start(newest) - 60);
        doubtful.keySet().forEach(minute -> {
            Bar whole = uncut.remove(minute);
            if (whole != null) {
                today.put(minute, whole);
            }
        });
        doubtful.clear();
    }

    /** The candles before today, or null while they are not known. It stays the same object until it is read again. */
    public synchronized List<Bar> past(Timeframe t) {
        if (t == Timeframe.S10) {
            return dayTrades == null ? List.of() : dayTrades.past();
        }
        return triedToday ? past.get(t) : null;
    }

    /**
     * When the first candle of a chart begins, in seconds. As long as some are missing, that is the first known one, and the
     * others are asked for.
     */
    public synchronized long first(Timeframe t, Span span) {
        List<Bar> before = past(t);
        long midnight = Timeframe.midnight(day);
        if (before == null) {
            return midnight;
        }
        if (t == Timeframe.S10) {
            Long first = dayTrades == null ? null : dayTrades.first();
            return first == null ? midnight : first;
        }
        if (span.days() == 0) {
            LocalDate from = span.first(day);
            return Math.max(from == null ? Long.MIN_VALUE : Timeframe.midnight(from), before.isEmpty() ? midnight : before.getFirst().time());
        }
        // Only days with regular hours and with trades count, today as well. The few trades of a weekend are extra.
        int missing = span.days() - (today.isEmpty() || MarketHours.isClosed(day) ? 0 : 1);
        int first = before.size();
        while (missing > 0 && first > 0) {
            LocalDate date = Timeframe.date(before.get(first - 1).time());
            first = Timeline.find(before, Timeframe.midnight(date));
            missing -= MarketHours.isClosed(date) ? 0 : 1;
        }
        if (first == 0) {
            // Even with enough days: what is known can begin in the middle of the first one.
            wantOlder(t);
        }
        return first == before.size() ? midnight : Timeframe.midnight(Timeframe.date(before.get(first).time()));
    }

    /** Asks for candles before the first known one. They come with the next ticks, if there are any. */
    synchronized void wantOlder(Timeframe t) {
        if (past.containsKey(t) && !isComplete(t) && wantOlder.add(t)) {
            version++;
        }
    }

    /** Whether the first candle that there is anywhere is known. All days come at once. */
    synchronized boolean isComplete(Timeframe t) {
        return past.containsKey(t) && (!t.isIntraday() || complete.contains(t));
    }

    /** Whether older candles are on their way, or why not. Null if nobody waits for any. */
    public synchronized String olderMessage(Timeframe t) {
        if (t == Timeframe.S10) {
            return dayTrades == null || dayTrades.isWhole() ? null : dayTrades.failure() == null ? "Loading older prices…" : "No older prices yet: " + dayTrades.failure();
        }
        boolean first = !past.containsKey(t);
        String wrong = first ? failure : olderFailure;
        return !first && (!reading.contains(t) || checking.contains(t)) && !wantOlder.contains(t) ? null : wrong == null ? "Loading older prices…" : "No older prices yet: " + wrong;
    }

    /** The candles of today. */
    public synchronized List<Bar> today(Timeframe t) {
        if (t == Timeframe.S10) {
            return dayTrades == null ? List.of() : dayTrades.newest();
        }
        return t.join(t.isIntraday() ? today.values() : today.values().stream().filter(b -> MarketHours.isRegular(b.time())).toList());
    }

    /** Whether the candles begin with the first trades of the day, so that an average since then is right. */
    public boolean hasWholeDay(Timeframe t) {
        return t != Timeframe.S10 || dayTrades != null && dayTrades.isWhole();
    }

    /** As far as they are known. The day before is there once the candles of a day were asked for. */
    public synchronized KeyLevels levels() {
        return KeyLevels.of(day, today.values(), past.get(Timeframe.DAY));
    }

    /** The average volume of the last days before today, or 0 while it is not known. */
    public synchronized long usualVolume() {
        List<Bar> days = past.getOrDefault(Timeframe.DAY, List.of());
        return (long) days.subList(Math.max(0, days.size() - USUAL_DAYS), days.size()).stream().mapToLong(Bar::volume).average().orElse(0);
    }

    /** The price limits that the exchanges sent today while this was connected, oldest first. */
    public synchronized List<Limits> limits() {
        return List.copyOf(limits);
    }

    private void endLimits(long time) {
        if (!limits.isEmpty() && limits.getLast().isOn()) {
            limits.set(limits.size() - 1, limits.getLast().until(time));
        }
    }

    /** Why there is nothing to draw or it is not up to date, or null. */
    public synchronized String message(Timeframe t) {
        return switch (feed.status()) {
            case FAILED -> feed.detail();
            case RECONNECTING -> "Reconnecting: " + feed.detail();
            case CONNECTING, LIVE -> t == Timeframe.S10 ? noSeconds() : past(t) == null ? failure != null ? failure : "Loading…"
                    : past(t).isEmpty() && today.isEmpty() ? "No price history for " + symbol : null;
        };
    }

    private String noSeconds() {
        return dayTrades == null ? "Candles of ten seconds need the trades of all exchanges. Start Genesis with Alpaca's paid feed"
                : dayTrades.first() != null ? null : dayTrades.failure() != null ? dayTrades.failure() : dayTrades.isWhole() ? "No trades yet today" : "Loading…";
    }

    @Override
    public synchronized void onTop(Top top) {
        if (top.volume() <= 0 || top.last() <= 0) {
            return;
        }
        // Most quotes only change the bid or ask. The volume tells when shares traded, and it starts over each day.
        long shares = lastVolume < 0 ? 0 : top.volume() - lastVolume;
        lastVolume = top.volume();
        long minute = Timeframe.M1.start(top.arrival().wall().getEpochSecond());
        if (shares > 0 && Timeframe.date(minute).equals(day)) {
            today.merge(minute, Bar.first(minute, top.last(), shares), (bar, first) -> trades ? bar.with(first.volume(), first.traded()) : bar.then(first));
            version++;
        }
    }

    @Override
    public synchronized void onMinute(Bar minute) {
        // On connecting the feed can repeat the last minute of an earlier day.
        if (Timeframe.date(minute.time()).equals(day)) {
            // It can also repeat one of today that the history has checked since then.
            if (!clean.contains(minute.time())) {
                put(minute);
            }
            finished = Math.max(finished, minute.time());
            version++;
        }
    }

    /** From a feed of all exchanges only: the last price of one of them is not the last price of the stock. */
    @Override
    public synchronized void on(FeedEvent event) {
        if (event instanceof FeedEvent.State s) {
            long now = clock.instant().getEpochSecond();
            if (!trades) {
                tradesSince = now;
            }
            boolean came = trades;
            trades = s.status() == FeedEvent.Status.LIVE;
            if (came && !trades) {
                doubtNewestTrades(now);
            }
            if (!trades) {
                // It does not tell what changes in the meantime.
                endLimits(now);
                version++;
            }
        } else if (event instanceof FeedEvent.Limits l && Timeframe.date(l.time().getEpochSecond()).equals(day)) {
            long from = l.time().getEpochSecond();
            endLimits(from);
            if (l.up() > 0 && l.down() > 0) {
                limits.add(new Limits(from, Long.MAX_VALUE, l.up(), l.down()));
            }
            version++;
        } else if (event instanceof FeedEvent.Trade t && t.setsLast()) {
            long minute = Timeframe.M1.start(t.time().getEpochSecond());
            if (!Timeframe.date(minute).equals(day)) {
                return;
            }
            Bar first = Bar.first(minute, Px.of(t.price()), 0);
            // If they came within the first second of a minute, some of that one's trades are missing.
            if (trades && minute > tradesSince) {
                counted.merge(minute, first, Bar::then);
            }
            if (minute > finished) {
                today.merge(minute, first, Bar::then);
                version++;
            }
        }
    }

    @Override
    public synchronized void onState(FeedEvent.State state) {
        feed = state;
        // What traded while it was away is only in the history.
        lastVolume = -1;
        nextToday = 0;
        version++;
    }

    @Override
    public void onBook(Book book) {
    }

    @Override
    public void onShorting(Shorting shorting) {
    }
}
