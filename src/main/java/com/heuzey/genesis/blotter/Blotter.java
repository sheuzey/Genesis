package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderManager.Notice;
import com.heuzey.genesis.orders.OrderManager.Tone;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One account's orders and results of the day. It keeps nothing between launches: the broker has all of it. It can cancel
 * orders but never sends any. For the UI thread.
 */
public final class Blotter implements AutoCloseable {

    private static final Notice NOTHING = new Notice("", Tone.INFO);

    private final Book book;
    private final DepthFeed depth;
    private final DayResults day;
    /** The live prices of what is held after trading it today. */
    private final Map<String, MarketState> quotes = new HashMap<>();
    /** Null until something is cancelled. */
    private OrderManager orders;

    /** @param history for the shares held from the day before, or null if there is none */
    public Blotter(Book book, DepthFeed depth, PriceHistory history) {
        this.book = book;
        this.depth = depth;
        day = new DayResults(book.account(), history);
    }

    /** The newest that is known, or null before the first answer. */
    public AccountDay day() {
        return day.day();
    }

    /** Why {@link #day} may be old, or null if it is not. */
    public String unknown() {
        return day.unknown();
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
        AccountDay d = day();
        if (d == null) {
            return List.of();
        }
        List<DayResult> results = new ArrayList<>();
        Set<String> open = new HashSet<>();
        d.orders().stream().map(Entry::symbol).distinct().sorted().forEach(symbol -> {
            DayResult r = day.of(symbol, price(symbol));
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

    /** The last trade, or null until there is one. */
    private BigDecimal price(String symbol) {
        Top top = quotes.containsKey(symbol) ? quotes.get(symbol).top() : null;
        return top != null && top.last() > 0 ? Px.toDecimal(top.last()) : null;
    }

    @Override
    public void close() {
        day.close();
        if (orders != null) {
            orders.close();
        }
        follow(Set.of());
    }
}
