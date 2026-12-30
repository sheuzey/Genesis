package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Holding;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What one account made today in each stock, worked out from its fills. A broker only has a number for what is still held.
 * The feed and the price history come in on threads of their own, and everything else is for the UI thread.
 */
public final class DayResults implements AccountFeed.DayListener, AutoCloseable {

    private static final long ASK_AGAIN = Duration.ofSeconds(30).toNanos();

    private final AccountFeed account;
    private final PriceHistory history;
    private final Openings openings = new Openings();
    /** Yesterday's closing prices, by symbol and today's date. */
    private final Map<String, BigDecimal> closes = new ConcurrentHashMap<>();
    /** When to ask for one of them again, or forever if there was an answer. */
    private final Map<String, Long> asked = new ConcurrentHashMap<>();
    private AccountDay day;
    private String unknown = "Loading";

    /** @param history for the shares held from the day before, or null if there is none */
    public DayResults(AccountFeed account, PriceHistory history) {
        this.account = account;
        this.history = history;
        account.followDay(this);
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

    /**
     * Today in one stock, or null before the first answer.
     *
     * @param last the price now, or null to take the one that the broker counts with
     */
    public DayResult of(String symbol, BigDecimal last) {
        AccountDay d;
        BigDecimal opening;
        synchronized (this) {
            d = day;
            opening = openings.of(symbol);
        }
        if (d == null) {
            return null;
        }
        List<Entry> orders = d.orders().stream().filter(e -> e.symbol().equals(symbol)).toList();
        Holding held = d.positions().get(symbol);
        return DayResult.of(symbol, orders, d.date(), opening, opening.signum() == 0 || orders.isEmpty() ? null : close(symbol, d.date()),
                last != null || held == null ? last : held.price(), held == null ? null : held.dayGain());
    }

    /** Null until it was loaded, and if there is none. */
    private BigDecimal close(String symbol, LocalDate today) {
        String key = symbol + " " + today;
        long now = System.nanoTime();
        Long again = asked.get(key);
        if (history != null && !closes.containsKey(key) && (again == null || again - now < 0)) {
            // Long enough for any answer. A failure makes it shorter.
            asked.put(key, now + 10 * ASK_AGAIN);
            Thread.ofVirtual().name("day-before").start(() -> {
                try {
                    BigDecimal found = lastBefore(history.days(symbol), today);
                    if (found != null) {
                        closes.put(key, found);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    asked.put(key, System.nanoTime() + ASK_AGAIN);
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
        account.unfollowDay(this);
    }
}
