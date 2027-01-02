package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Goes through all stocks every few seconds and lists those that moved a lot on much volume, also before the opening. It only
 * works while it is open, so it costs nothing without its window. Beside that it listens to every trade of the stocks at the
 * user's prices, and so notices at once when one of them starts to run ({@link Runs}).
 */
public final class Scanner {

    /** May block. Gives the float of every stock that it knows, by symbol. */
    public interface Floats extends Callable<Map<String, Long>> {
    }

    /**
     * @param day     the day that the list is about, or null before the first answer. At night and on a weekend it is the last trading day
     * @param movers  the largest change first
     * @param stocks  how many were looked at
     * @param at      when, or null before the first answer
     * @param problem why the list is not up to date, or empty
     * @param missing what the list does without, or empty
     */
    public record Result(LocalDate day, List<Mover> movers, int stocks, Instant at, String problem, String missing) {
        static final Result NONE = new Result(null, List.of(), 0, null, "", "");
    }

    /** All stocks each time, so that a new mover is there soon. That takes 7% of one core (measured on 2026-12-31). */
    private static final long EVERY = 3;
    private static final Duration NEWS_EVERY = Duration.ofSeconds(30);
    private static final Duration RETRY = Duration.ofSeconds(30);
    /** Longer, because the site with the list of all stocks also has the halts, and only takes one request a minute for those. */
    private static final Duration LISTINGS_RETRY = Duration.ofMinutes(1);
    private static final int MOST = 200;
    private static final LocalTime BEGINS = LocalTime.of(4, 0);
    /**
     * The trades of all stocks would be 100 megabits a second at the opening, and the ladders get theirs over the same
     * connection. Those from $1 to $20 are a quarter of that (measured on the trades of 2026-12-18). If more stocks than this
     * fit, the busiest are left out: they make up most of the trades, and they are no small companies.
     */
    private static final int MOST_WATCHED = 3_500;
    /** Stocks close to the user's prices are followed too, as part of these. */
    private static final double MARGIN = 0.2;
    private static final Duration WATCH_EVERY = Duration.ofSeconds(30);

    private final ScanSource source;
    private final Floats floats;
    /** Null if it does not have all trades. */
    private final TradeFeed trades;
    private final Clock clock;
    private final Runs runs = new Runs(this::began);
    private final TradeListener toRuns = this::onLive;
    /** What hears of a new run. */
    private volatile Runnable onRun = () -> {
    };
    /** Whether the live trades come, or null before they were asked for. */
    private volatile FeedEvent.State live;
    /** Trades may be missing since the newest prices that {@link #runs} knows, so none counts before it has others. Guarded by {@link #runs} where it changes. */
    private volatile boolean hasGap;
    private volatile Set<String> watched = Set.of();
    private boolean isClosed;
    /** Null while it is closed. */
    private ScheduledExecutorService timer;
    private volatile ScanFilter filter = ScanFilter.USUAL;
    private volatile Result result = Result.NONE;
    /** When each stock last traded. */
    private volatile Map<String, Instant> lastTrades = Map.of();

    // Used by one scan at a time.
    private LocalDate day;
    private volatile Map<String, Listing> listings = Map.of();
    /** Why there are no listings of this day, or null, and when to ask for them again. */
    private Exception withoutListings;
    private Instant listingsAgain = Instant.MIN;
    private volatile Map<String, Long> free;
    private String withoutFloats = "";
    private Instant floatsAgain = Instant.MIN;
    private volatile Map<String, Headline> news = Map.of();
    private Set<String> newsOf = Set.of();
    private Instant newsAgain = Instant.MIN;
    private String withoutNews = "";
    /** When each stock came into the list. */
    private final Map<String, Instant> since = new HashMap<>();
    private ScanFilter scanned;
    private Runs.Rule rule;
    private Instant watchAgain = Instant.MIN;

    /** @param trades where the live trades come from, or null without runs */
    public Scanner(ScanSource source, Floats floats, TradeFeed trades) {
        this(source, floats, trades, Clock.systemUTC());
    }

    Scanner(ScanSource source, Floats floats, TradeFeed trades, Clock clock) {
        this.source = source;
        this.floats = floats;
        this.trades = trades;
        this.clock = clock;
    }

    /** Starts to look, if it does not do so already. */
    public synchronized void open() {
        if (timer == null) {
            isClosed = false;
            timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("scanner").factory());
            // Prices from before it was closed would look like a jump.
            timer.execute(() -> {
                runs.clear();
                rule = null;
            });
            timer.scheduleWithFixedDelay(this::scan, 0, EVERY, TimeUnit.SECONDS);
        }
    }

    public synchronized void close() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
        isClosed = true;
        if (trades != null && !watched.isEmpty()) {
            trades.watch(Set.of(), toRuns);
            watched = Set.of();
            live = null;
        }
    }

    /** The list changes with the next scan, which begins at once. */
    public synchronized void filter(ScanFilter next) {
        filter = next;
        if (timer != null) {
            timer.execute(this::scan);
        }
    }

    /** Asks again for what was missing, for when the user has added a key. */
    public synchronized void retry() {
        if (timer != null) {
            timer.execute(() -> {
                floatsAgain = Instant.MIN;
                listingsAgain = Instant.MIN;
            });
        }
    }

    public Result result() {
        return result;
    }

    /** Whether a stock has traded since a moment, as far as this knows. */
    public boolean hasTradedSince(String symbol, Instant moment) {
        Instant last = lastTrades.get(symbol);
        return last != null && last.isAfter(moment);
    }

    /** The name of the company, or empty. */
    public String name(String symbol) {
        Listing l = listings.get(symbol);
        return l == null ? "" : l.name();
    }

    /** The last trading day that has begun. Before 4 AM and on a weekend that is an earlier one. */
    static LocalDate day(Instant now) {
        ZonedDateTime t = now.atZone(FeedInfo.MARKET);
        LocalDate day = t.toLocalTime().isBefore(BEGINS) ? t.toLocalDate().minusDays(1) : t.toLocalDate();
        while (MarketHours.isClosed(day)) {
            day = day.minusDays(1);
        }
        return day;
    }

    private static LocalDate dayBefore(LocalDate day) {
        return day(day.minusDays(1).atTime(LocalTime.NOON).atZone(FeedInfo.MARKET).toInstant());
    }

    synchronized boolean isOpen() {
        return timer != null;
    }

    void scan() {
        try {
            result = look();
        } catch (InterruptedException e) {
            // It was closed.
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Result old = result;
            result = new Result(old.day, old.movers, old.stocks, old.at, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), old.missing);
        }
    }

    private Result look() throws Exception {
        Instant now = clock.instant();
        LocalDate today = day(now);
        ScanFilter wanted = filter;
        if (!today.equals(day)) {
            listings = listings(today, now);
            day = today;
            lastTrades = Map.of();
            free = null;
            floatsAgain = Instant.MIN;
            news = Map.of();
            newsOf = Set.of();
            since.clear();
            scanned = null;
            runs.clear();
            rule = null;
        }
        FeedEvent.State before = live;
        Map<String, Traded> traded = new HashMap<>(source.traded(listings.keySet(), today));
        Map<String, Instant> last = new HashMap<>(lastTrades);
        traded.forEach((symbol, t) -> {
            if (t.at() != null) {
                last.put(symbol, t.at());
            }
        });
        lastTrades = last;
        closeGap(traded, before);

        List<Listing> moved = listings.values().stream().filter(l -> traded.containsKey(l.symbol()) && l.closeBefore() > 0
                && wanted.takesPrice(traded.get(l.symbol()).price()) && change(l, traded.get(l.symbol())) >= wanted.change()).toList();
        List<String> unknown = moved.stream().map(Listing::symbol).filter(s -> traded.get(s).volume() == Traded.UNKNOWN).toList();
        if (!unknown.isEmpty()) {
            Map<String, Long> volumes = source.volumes(unknown, today);
            unknown.forEach(s -> traded.computeIfPresent(s, (k, t) -> new Traded(t.price(), volumes.getOrDefault(s, 0L), t.at())));
        }
        watch(traded, wanted, now);
        floats(now);
        List<Listing> kept = moved.stream().filter(l -> wanted.takesVolume(relative(l, traded.get(l.symbol())))
                        && wanted.takesFloat(floatOf(l)))
                .sorted(Comparator.comparingDouble((Listing l) -> change(l, traded.get(l.symbol()))).reversed().thenComparing(Listing::symbol)).limit(MOST).toList();
        news(Stream.concat(kept.stream().map(Listing::symbol), runs.list(now).stream().map(Runs.Run::symbol)).distinct().limit(MOST).toList(), now);

        // What the user just asked for is not new.
        boolean first = !wanted.equals(scanned);
        scanned = wanted;
        List<Mover> movers = new ArrayList<>();
        for (Listing l : kept) {
            Traded t = traded.get(l.symbol());
            Headline article = news.get(l.symbol());
            if (!wanted.withNews() || article != null) {
                since.putIfAbsent(l.symbol(), first ? Instant.MIN : now);
                movers.add(new Mover(l, t, change(l, t), relative(l, t), floatOf(l), article, since.get(l.symbol())));
            }
        }
        return new Result(today, List.copyOf(movers), traded.size(), now, "", String.join(". ", List.of(withoutFloats, withoutNews).stream().filter(s -> !s.isEmpty()).toList()));
    }

    /** Each try is a large download and many requests, so after a failure it waits. */
    private Map<String, Listing> listings(LocalDate today, Instant now) throws Exception {
        if (withoutListings != null && now.isBefore(listingsAgain)) {
            throw withoutListings;
        }
        try {
            withoutListings = null;
            return source.listings(today);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            withoutListings = e;
            listingsAgain = now.plus(LISTINGS_RETRY);
            throw e;
        }
    }

    private static double change(Listing l, Traded t) {
        return change(l, t.price());
    }

    private static double change(Listing l, long price) {
        return l.closeBefore() <= 0 ? Double.NaN : 100.0 * (price - l.closeBefore()) / l.closeBefore();
    }

    /** Null if it is not known. One from before a split is many times too high, and with it the stock would not be in the list. */
    private Long floatOf(Listing l) {
        Map<String, Long> known = free;
        return known == null || l.split() != null ? null : known.get(l.symbol());
    }

    // Runs

    /** Follows the stocks that the user looks for. Stocks that were followed stay, unless the user changes the numbers. */
    private void watch(Map<String, Traded> traded, ScanFilter wanted, Instant now) {
        Runs.Rule next = wanted.rule();
        boolean isSame = Objects.equals(rule, next);
        if (trades == null || isSame && (next == null || now.isBefore(watchAgain))) {
            return;
        }
        watchAgain = now.plus(WATCH_EVERY);
        Map<Listing, Long> stocks = new HashMap<>();
        if (next != null) {
            for (Listing l : listings.values()) {
                // One that did not trade yet today is still where it closed.
                long price = traded.containsKey(l.symbol()) ? traded.get(l.symbol()).price() : l.closeBefore();
                if (isSame && watched.contains(l.symbol()) || price > 0 && price >= next.lowest() * (1 - MARGIN) && (next.highest() == 0 || price <= next.highest() * (1 + MARGIN))) {
                    stocks.put(l, price);
                }
            }
            if (stocks.size() > MOST_WATCHED) {
                stocks.keySet().stream().sorted(Comparator.comparingLong(Listing::usualVolume).reversed().thenComparing(Listing::symbol)).limit(stocks.size() - MOST_WATCHED).toList().forEach(stocks::remove);
            }
        }
        rule = next;
        runs.follow(stocks, next);
        Set<String> symbols = stocks.keySet().stream().map(Listing::symbol).collect(Collectors.toUnmodifiableSet());
        synchronized (this) {
            if (!isClosed && !symbols.equals(watched)) {
                watched = symbols;
                trades.watch(symbols, toRuns);
            }
        }
    }

    private void onLive(FeedEvent event) {
        if (event instanceof FeedEvent.Trade t) {
            if (t.atMarket() && !hasGap) {
                runs.trade(t.symbol(), Px.of(t.price()), t.size().longValue(), t.setsLast(), t.time());
            }
        } else if (event instanceof FeedEvent.State s) {
            synchronized (runs) {
                hasGap |= s.status() != FeedEvent.Status.LIVE || live != null && live.status() != FeedEvent.Status.LIVE;
                live = s;
            }
        }
    }

    /**
     * After a break in the trades the runs go on from the prices of now. Otherwise a stock that rose slowly meanwhile would look like one that jumped.
     *
     * @param before whether the trades came when these prices were asked for. If not, others may be missing since then
     */
    private void closeGap(Map<String, Traded> traded, FeedEvent.State before) {
        synchronized (runs) {
            // Also if the trades failed: Alpaca may only not have answered, and then they come anyway.
            if (hasGap && before != null && before == live && before.status() != FeedEvent.Status.RECONNECTING) {
                runs.restart(traded.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().price())));
                hasGap = false;
            }
        }
    }

    private void began(Runs.Run run) {
        Listing l = listings.get(run.symbol());
        if (l != null && filter.takesFloat(floatOf(l))) {
            onRun.run();
        }
    }

    /** @param next is called at once when a stock starts to run that did not do so lately, on the thread of the trades */
    public void onRun(Runnable next) {
        onRun = next;
    }

    /** The stocks that run, or did so lately, newest first. */
    public List<Runner> runners() {
        List<Runner> all = new ArrayList<>();
        for (Runs.Run r : runs.list(clock.instant())) {
            Listing l = listings.get(r.symbol());
            if (l != null && filter.takesFloat(floatOf(l))) {
                all.add(new Runner(l, r, change(l, r.price()), floatOf(l), news.get(r.symbol())));
            }
        }
        return all;
    }

    /** Of how many stocks it hears every trade. */
    public int listensTo() {
        FeedEvent.State now = live;
        return now != null && now.status() == FeedEvent.Status.LIVE ? watched.size() : 0;
    }

    /** Why it hears nothing, or empty. */
    public String silence() {
        FeedEvent.State now = live;
        return trades == null || now == null || now.status() == FeedEvent.Status.LIVE ? "" : now.detail();
    }

    private static double relative(Listing l, Traded t) {
        return l.usualVolume() <= 0 ? Double.NaN : (double) t.volume() / l.usualVolume();
    }

    /** The list is useful without them, so a failure here is only mentioned. */
    private void floats(Instant now) throws InterruptedException {
        if (free != null || now.isBefore(floatsAgain)) {
            return;
        }
        try {
            free = floats.call();
            withoutFloats = "";
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            floatsAgain = now.plus(RETRY);
            withoutFloats = "No floats: " + e.getMessage();
        }
    }

    private void news(List<String> symbols, Instant now) throws InterruptedException {
        if (symbols.isEmpty() || now.isBefore(newsAgain) && (!withoutNews.isEmpty() || newsOf.containsAll(symbols))) {
            return;
        }
        try {
            news = source.news(symbols, Instant.ofEpochSecond(MarketHours.close(dayBefore(day))));
            newsOf = new HashSet<>(symbols);
            withoutNews = "";
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            withoutNews = "No news: " + e.getMessage();
        }
        newsAgain = now.plus(NEWS_EVERY);
    }
}
