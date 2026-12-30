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
 * The candles of one symbol, for all charts of a window. Days before today come from the price history, once per
 * timeframe, and older ones piece by piece while a chart asks for them. The largest candles are put together from smaller
 * ones. Today is kept as one-minute candles, whatever the charts show: they too are read at first, and then the live quotes
 * build the newest one until the feed sends that minute in its final form. With live trades of all exchanges those set its
 * prices, and the quotes only add the shares, which they have in full.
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
    private final TreeMap<Long, Bar> today = new TreeMap<>();
    private LocalDate day;
    private FeedEvent.State feed = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);
    /** The day's volume in the last quote, or -1 before the first one. */
    private long lastVolume = -1;
    /** Whether the trades themselves come, too. */
    private boolean trades;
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
     * @param wanted the timeframes on screen
     */
    public synchronized void tick(Collection<Timeframe> wanted) {
        long now = clock.instant().getEpochSecond();
        LocalDate date = Timeframe.date(now);
        if (!date.equals(day)) {
            day = date;
            past.clear();
            today.clear();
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
        for (Timeframe t : wanted.stream().map(Timeframe::source).distinct().toList()) {
            if (!past.containsKey(t) && now >= nextPast && reading.add(t)) {
                read(date, () -> t.join(t.read(history, symbol, date).stream().filter(b -> b.time() < midnight).toList()), (bars, wrong) -> {
                    reading.remove(t);
                    if (bars == null) {
                        failure = wrong;
                        nextPast = now + RETRY_SOON;
                    } else {
                        failure = null;
                        know(t, List.copyOf(bars));
                    }
                });
            }
            if (past.containsKey(t) && wantOlder.contains(t) && now >= nextOlder && readingOlder.add(t)) {
                readOlder(t, date, now);
            }
        }
    }

    private void readOlder(Timeframe t, LocalDate date, long now) {
        List<Bar> known = past.get(t);
        long before = known.isEmpty() ? t.first(date) : known.getFirst().time();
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
            } else {
                know(t, Stream.concat(bars.stream(), known.stream()).toList());
            }
        });
    }

    /** Keeps these, and the larger candles that come from them. One that goes on today is not one of the past. */
    private void know(Timeframe source, List<Bar> bars) {
        long midnight = Timeframe.midnight(day);
        for (Timeframe t : Timeframe.values()) {
            if (t.source() == source) {
                past.put(t, t == source ? bars : t.join(bars.subList(0, Timeline.find(bars, t.start(midnight)))));
            }
        }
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
        today.merge(bar.time(), bar, (old, read) -> complete || read.volume() > old.volume() ? read : old);
    }

    /** The candles before today, or null while they are not known. It stays the same object until it is read again. */
    public synchronized List<Bar> past(Timeframe t) {
        return triedToday ? past.get(t) : null;
    }

    /**
     * What a chart needs to know about these candles to choose between them and others.
     *
     * @param view what the user looks at
     */
    public synchronized Zoom.Known known(Timeframe t, Zoom.View view) {
        List<Bar> before = past(t);
        Timeline all = before == null ? null : new Timeline(t, before, today(t));
        return all == null || all.count() == 0 ? Zoom.Known.unread(t.source().first(day)) : Zoom.Known.of(all, isComplete(t), view);
    }

    /** Asks for candles before the first known one. They come with the next ticks, if there are any. */
    public synchronized void wantOlder(Timeframe t) {
        if (past.containsKey(t) && !isComplete(t) && wantOlder.add(t.source())) {
            version++;
        }
    }

    /** Whether the first candle that there is anywhere is known. All days come at once. */
    public synchronized boolean isComplete(Timeframe t) {
        return past.containsKey(t) && (!t.isIntraday() || complete.contains(t.source()));
    }

    /** Whether older candles are on their way, or why not. Null if nobody waits for any. */
    public synchronized String olderMessage(Timeframe t) {
        boolean first = !past.containsKey(t);
        String wrong = first ? failure : olderFailure;
        return !first && !wantOlder.contains(t.source()) ? null : wrong == null ? "Loading older prices…" : "No older prices yet: " + wrong;
    }

    /** The candles of today. For weeks and months that is the one that goes on, with its earlier days. */
    public synchronized List<Bar> today(Timeframe t) {
        if (t.isIntraday()) {
            return t.join(today.values());
        }
        List<Bar> parts = new ArrayList<>();
        List<Bar> days = past.getOrDefault(Timeframe.DAY, List.of());
        if (t != Timeframe.DAY) {
            parts.addAll(days.subList(Timeline.find(days, t.start(Timeframe.midnight(day))), days.size()));
        }
        today.values().stream().filter(b -> MarketHours.isRegular(b.time())).forEach(parts::add);
        return t.join(parts);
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
            today.put(minute.time(), minute);
            finished = Math.max(finished, minute.time());
            version++;
        }
    }

    /** From a feed of all exchanges only: the last price of one of them is not the last price of the stock. */
    @Override
    public synchronized void on(FeedEvent event) {
        if (event instanceof FeedEvent.State s) {
            trades = s.status() == FeedEvent.Status.LIVE;
            if (!trades) {
                // It does not tell what changes in the meantime.
                endLimits(clock.instant().getEpochSecond());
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
            if (minute > finished && Timeframe.date(minute).equals(day)) {
                today.merge(minute, Bar.first(minute, Px.of(t.price()), 0), Bar::then);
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
