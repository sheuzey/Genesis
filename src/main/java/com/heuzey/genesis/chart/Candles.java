package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.PriceHistory;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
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
 * timeframe, and older ones piece by piece while a chart asks for them. Today is kept as one-minute candles, whatever the
 * charts show: they too are read at first, and then the live quotes build the newest one until the feed sends that minute
 * in its final form.
 *
 * <p>Feed threads write and the UI thread reads.
 */
public final class Candles implements DepthListener {

    /** Reading today again fills any gap and picks up corrections. All times here are in seconds. */
    private static final long READ_EVERY = 300;
    private static final long RETRY_SOON = 10;
    private static final long RETRY_LATER = 60;
    // Regular hours, for the daily candle. On the few days that close early it also counts trades after the close.
    private static final LocalTime OPEN = LocalTime.of(9, 30);
    private static final LocalTime CLOSE = LocalTime.of(16, 0);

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
        for (Timeframe t : wanted) {
            if (!past.containsKey(t) && now >= nextPast && reading.add(t)) {
                read(date, () -> t.join(t.read(history, symbol, date).stream().filter(b -> b.time() < midnight).toList()), (bars, wrong) -> {
                    reading.remove(t);
                    if (bars == null) {
                        failure = wrong;
                        nextPast = now + RETRY_SOON;
                    } else {
                        failure = null;
                        past.put(t, List.copyOf(bars));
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
        today.merge(bar.time(), bar, (old, read) -> complete || read.volume() > old.volume() ? read : old);
    }

    /** The candles before today, or null while they are not known. It stays the same object until it is read again. */
    public synchronized List<Bar> past(Timeframe t) {
        return triedToday ? past.get(t) : null;
    }

    /** Asks for candles before the first known one. They come with the next ticks, if there are any. */
    public synchronized void wantOlder(Timeframe t) {
        if (past.containsKey(t) && !complete.contains(t) && wantOlder.add(t)) {
            version++;
        }
    }

    /** Whether older candles are on their way, or why not. Null if nobody waits for any. */
    public synchronized String olderMessage(Timeframe t) {
        return !wantOlder.contains(t) ? null : olderFailure == null ? "Loading older prices…" : "No older prices yet: " + olderFailure;
    }

    public synchronized List<Bar> today(Timeframe t) {
        return t.join(t == Timeframe.DAY ? today.values().stream().filter(b -> isRegular(b.time())).toList() : today.values());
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

    private static boolean isRegular(long time) {
        LocalTime t = Instant.ofEpochSecond(time).atZone(MARKET).toLocalTime();
        return !t.isBefore(OPEN) && t.isBefore(CLOSE);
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
            today.merge(minute, Bar.first(minute, top.last(), shares), (bar, first) -> bar.then(first));
            version++;
        }
    }

    @Override
    public synchronized void onMinute(Bar minute) {
        // On connecting the feed can repeat the last minute of an earlier day.
        if (Timeframe.date(minute.time()).equals(day)) {
            today.put(minute.time(), minute);
            version++;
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
