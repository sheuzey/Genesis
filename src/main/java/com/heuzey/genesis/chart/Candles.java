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

    private final String symbol;
    private final PriceHistory history;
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
    /** Since when all trades come. */
    private long tradesSince;
    /** The newest minute that is known in its final form. */
    private long finished;
    /** Today's price limits, as far as the exchanges sent them. Oldest first. */
    private final List<Limits> limits = new ArrayList<>();

    private final Set<Timeframe> reading = EnumSet.noneOf(Timeframe.class);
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

    public Candles(String symbol, PriceHistory history) {
        this(symbol, history, Clock.systemUTC(), task -> Thread.ofVirtual().start(task));
    }

    Candles(String symbol, PriceHistory history, Clock clock, Executor background) {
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
        return version;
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
            limits.clear();
            finished = 0;
            reading.clear();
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
            read(date, () -> history.minutes(symbol, 1, Instant.ofEpochSecond(midnight)), (bars, wrong) -> {
                readingToday = false;
                triedToday = true;
                nextToday = now + (bars == null ? RETRY_LATER : READ_EVERY);
                if (bars == null) {
                    failure = wrong;
                } else {
                    bars.stream().filter(b -> b.time() >= midnight).forEach(b -> keep(b, now));
                }
            });
        }
        Map<Timeframe, LocalDate> first = new EnumMap<>(Timeframe.class);
        wanted.forEach(w -> first.merge(w.getKey(), w.getValue().reading(date), (a, b) -> a.isBefore(b) ? a : b));
        first.forEach((t, from) -> {
            if (!past.containsKey(t) || t.isIntraday() && from.isBefore(readFrom.get(t))) {
                if (now >= nextPast && reading.add(t)) {
                    readPast(t, from, date, now);
                }
            } else if (wantOlder.contains(t) && now >= nextOlder && readingOlder.add(t)) {
                readOlder(t, date, now);
            }
        });
    }

    private void readPast(Timeframe t, LocalDate from, LocalDate date, long now) {
        long midnight = Timeframe.midnight(date);
        read(date, () -> t.join(t.read(history, symbol, from).stream().filter(b -> b.time() < midnight).toList()), (bars, wrong) -> {
            reading.remove(t);
            if (past.containsKey(t)) {
                olderFailure = wrong;
            } else {
                failure = wrong;
            }
            if (bars == null) {
                nextPast = now + RETRY_SOON;
                return;
            }
            readFrom.put(t, from);
            // A chart asks again if that was not enough.
            wantOlder.remove(t);
            List<Bar> known = past.getOrDefault(t, List.of());
            past.put(t, bars.isEmpty() ? known : Stream.concat(known.subList(0, Timeline.find(known, bars.getFirst().time())).stream(), bars.stream()).toList());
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
    private void read(LocalDate date, Callable<List<Bar>> source, BiConsumer<List<Bar>, String> use) {
        background.execute(() -> {
            List<Bar> bars = null;
            String wrong = null;
            try {
                bars = source.call();
            } catch (Exception e) {
                wrong = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            synchronized (this) {
                if (date.equals(day)) {
                    use.accept(bars, wrong);
                    version++;
                }
            }
        });
    }

    /** Takes a minute from the history. The newest one was still going on, so then the one that saw more trades is better. */
    private void keep(Bar bar, long asked) {
        boolean complete = bar.time() + 120 <= asked;
        today.merge(bar.time(), checked(bar), (old, read) -> complete || read.volume() > old.volume() ? read : old);
    }

    /** Without the prices of trades that do not count, if the others are known. */
    private Bar checked(Bar minute) {
        Bar trades = counted.get(minute.time());
        return trades == null ? minute : minute.within(trades);
    }

    /** The candles before today, or null while they are not known. It stays the same object until it is read again. */
    public synchronized List<Bar> past(Timeframe t) {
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
        boolean first = !past.containsKey(t);
        String wrong = first ? failure : olderFailure;
        return !first && !reading.contains(t) && !wantOlder.contains(t) ? null : wrong == null ? "Loading older prices…" : "No older prices yet: " + wrong;
    }

    /** The candles of today. */
    public synchronized List<Bar> today(Timeframe t) {
        return t.join(t.isIntraday() ? today.values() : today.values().stream().filter(b -> MarketHours.isRegular(b.time())).toList());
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
            case CONNECTING, LIVE -> past(t) == null ? failure != null ? failure : "Loading…"
                    : past(t).isEmpty() && today.isEmpty() ? "No price history for " + symbol : null;
        };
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
            today.put(minute.time(), checked(minute));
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
            trades = s.status() == FeedEvent.Status.LIVE;
            if (!trades) {
                // The connection can have been gone for some seconds before anyone noticed.
                counted.tailMap(Timeframe.M1.start(now) - 60).clear();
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
            if (trades && minute >= tradesSince) {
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
