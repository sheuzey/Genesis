package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Holding;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderManager.Notice;
import com.heuzey.genesis.orders.OrderManager.Tone;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * One account's orders and results of the day. It keeps nothing between launches: the broker has all of it. It can cancel
 * orders but never sends any. The feed calls in on its own threads, and everything else is for the UI thread.
 */
public final class Blotter implements AccountFeed.DayListener, AutoCloseable {

    private static final Notice NOTHING = new Notice("", Tone.INFO);

    private final Book book;
    private final DepthFeed depth;
    private final PriceHistory history;
    private final Openings openings = new Openings();
    /** The live prices of what is held after trading it today. */
    private final Map<String, MarketState> quotes = new HashMap<>();
    /** Yesterday's closing prices, by symbol and today's date. */
    private final Map<String, BigDecimal> closes = new ConcurrentHashMap<>();
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService loader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("blotter-prices").factory());
    private AccountDay day;
    private String unknown = "Loading";
    /** Null until something is cancelled. */
    private OrderManager orders;

    /** @param history for the shares held from the day before, or null if there is none */
    public Blotter(Book book, DepthFeed depth, PriceHistory history) {
        this.book = book;
        this.depth = depth;
        this.history = history;
        book.account().followDay(this);
    }

    @Override
    public synchronized void onDay(AccountDay newDay) {
        // Two readers can finish out of order. The older answer loses.
        if (day == null || newDay.asOf() - day.asOf() >= 0) {
            openings.read(newDay);
            day = newDay;
            unknown = null;
        }
    }

    @Override
    public synchronized void onUnknown(String reason) {
        unknown = reason;
    }

    /** The newest that is known, or null before the first answer. */
    public synchronized AccountDay day() {
        return day;
    }

    /** Why {@link #day} may be old, or null if it is not. */
    public synchronized String unknown() {
        return unknown;
    }

    public boolean canCancel() {
        return book.desk() != null;
    }

    /** Asks the broker to cancel an order of {@link #day}. Returns at once, and {@link #notice} tells how it went. */
    public void cancel(String id) {
        if (orders == null) {
            orders = book.desk().get().manager();
        }
        orders.cancel(id);
    }

    /** The latest about a cancel. Empty before there was one. */
    public Notice notice() {
        return orders == null ? NOTHING : orders.notice();
    }

    /** One for each stock traded today, by symbol. Works them out with the prices of this moment. */
    public List<DayResult> results() {
        AccountDay d;
        Map<String, BigDecimal> before = new HashMap<>();
        Map<String, List<Entry>> orders;
        synchronized (this) {
            d = day;
            if (d == null) {
                return List.of();
            }
            orders = d.orders().stream().collect(Collectors.groupingBy(Entry::symbol, TreeMap::new, Collectors.toList()));
            orders.keySet().forEach(s -> before.put(s, openings.of(s)));
        }
        List<DayResult> results = new ArrayList<>();
        Set<String> open = new HashSet<>();
        orders.forEach((symbol, all) -> {
            BigDecimal close = before.get(symbol).signum() == 0 ? null : close(symbol, d.date());
            Holding held = d.positions().get(symbol);
            DayResult r = DayResult.of(symbol, all, d.date(), before.get(symbol), close, price(symbol, held), held == null ? null : held.dayGain());
            if (r.trades() > 0) {
                results.add(r);
                if (r.position().signum() != 0) {
                    open.add(symbol);
                }
            }
        });
        follow(open);
        return results;
    }

    private void follow(Set<String> symbols) {
        quotes.entrySet().removeIf(q -> {
            boolean gone = !symbols.contains(q.getKey());
            if (gone) {
                depth.unsubscribe(q.getValue());
            }
            return gone;
        });
        symbols.forEach(s -> quotes.computeIfAbsent(s, k -> {
            MarketState m = new MarketState();
            depth.subscribe(k, m);
            return m;
        }));
    }

    /** The last trade, or what the broker counts with until there is one. Null if neither is known. */
    private BigDecimal price(String symbol, Holding held) {
        Top top = quotes.containsKey(symbol) ? quotes.get(symbol).top() : null;
        return top != null && top.last() > 0 ? Px.toDecimal(top.last()) : held == null ? null : held.price();
    }

    /** Null until it was loaded, and if there is none. */
    private BigDecimal close(String symbol, LocalDate today) {
        String key = symbol + " " + today;
        if (history != null && asked.add(key)) {
            loader.execute(() -> {
                try {
                    BigDecimal found = lastBefore(history.days(symbol), today);
                    if (found != null) {
                        closes.put(key, found);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    loader.schedule(() -> asked.remove(key), 30, TimeUnit.SECONDS);
                }
            });
        }
        return closes.get(key);
    }

    /** Null if there is none from the days just before. An older one would be wrong. */
    private static BigDecimal lastBefore(List<Bar> days, LocalDate today) {
        for (Bar b : days.reversed()) {
            LocalDate date = Instant.ofEpochSecond(b.time()).atZone(FeedInfo.MARKET).toLocalDate();
            if (date.isBefore(today)) {
                return date.isBefore(today.minusDays(7)) ? null : Px.toDecimal(b.close());
            }
        }
        return null;
    }

    @Override
    public void close() {
        book.account().unfollowDay(this);
        if (orders != null) {
            orders.close();
        }
        follow(Set.of());
        loader.shutdownNow();
    }
}
