package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.BookedTrades;
import com.heuzey.genesis.feed.FeedInfo;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Re-reads the position and open orders over REST: on a timer, and at once when {@link #refresh} is called or the stream
 * has news of an order.
 */
public final class SchwabAccountFeed implements AccountFeed {

    private final SchwabRest rest;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("schwab-account").factory());
    private final AtomicBoolean queued = new AtomicBoolean();
    /** Good-till-cancelled orders can be this old. */
    private static final Duration OLDEST = Duration.ofDays(60);
    /** Trades are asked for in parts of this length, with a pause between them, so that orders keep most of Schwab's limit. */
    private static final Duration PART = Duration.ofDays(30);
    private static final Duration PAUSE = Duration.ofMillis(500);

    /** On this day, only orders entered since then can still matter. */
    private record Recent(String hash, LocalDate day, Instant from) {
    }

    private volatile Recent recent;
    /** So many trades in one answer mean that there can be more. */
    private final int mostTrades;
    /** Every listener, with the symbol it follows. */
    private final Map<Listener, String> following = new ConcurrentHashMap<>();
    private final Set<DayListener> days = ConcurrentHashMap.newKeySet();
    private final SchwabAccount account;
    /** Set when only a new login can help, so a rejected login is not sent again and again. Reader thread only. */
    private boolean needsLogin;

    public SchwabAccountFeed(SchwabRest rest, SchwabAccount account) {
        this(rest, account, Duration.ofSeconds(3), 3_000);
    }

    SchwabAccountFeed(SchwabRest rest, SchwabAccount account, Duration every) {
        this(rest, account, every, 3_000);
    }

    SchwabAccountFeed(SchwabRest rest, SchwabAccount account, Duration every, int mostTrades) {
        this.rest = rest;
        this.mostTrades = mostTrades;
        this.account = account;
        reader.scheduleWithFixedDelay(() -> {
            if (!needsLogin) {
                read();
            }
        }, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void follow(String symbol, Listener listener) {
        following.put(listener, symbol);
        refresh();
    }

    @Override
    public void unfollow(Listener listener) {
        following.remove(listener);
    }

    @Override
    public void followDay(DayListener listener) {
        days.add(listener);
        refresh();
    }

    @Override
    public void unfollowDay(DayListener listener) {
        days.remove(listener);
    }

    /** Many calls at once cause one read. */
    @Override
    public void refresh() {
        if (!reader.isShutdown() && queued.compareAndSet(false, true)) {
            reader.execute(() -> {
                queued.set(false);
                read();
            });
        }
    }

    /** A message from the stream. A fill in it is told at once. For the rest it only means that it is time to read again. */
    public void onActivity(JsonNode message) {
        Activity a = SchwabMessages.activity(message);
        following.keySet().forEach(listener -> listener.onActivity(a));
        refresh();
    }

    @Override
    public void close() {
        following.clear();
        days.clear();
        reader.shutdownNow();
    }

    /** One look at the account serves every listener. */
    private void read() {
        if (following.isEmpty() && days.isEmpty()) {
            return;
        }
        Map<Listener, String> now = Map.copyOf(following);
        try {
            needsLogin = false;
            Account a = fetch(fills -> now.forEach((listener, symbol) -> tell(listener, symbol, () -> listener.onFills(fills))));
            now.forEach((listener, symbol) -> tell(listener, symbol, () -> listener.onSnapshot(a.snapshot(symbol))));
            if (!days.isEmpty()) {
                AccountDay day = a.day(LocalDate.now(FeedInfo.MARKET));
                days.forEach(d -> d.onDay(day));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            needsLogin = e instanceof SchwabAuth.LoginRequired;
            String why = e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not read the account";
            now.forEach((listener, symbol) -> tell(listener, symbol, () -> listener.onUnknown(why)));
            days.forEach(d -> d.onUnknown(why));
        }
    }

    private void tell(Listener listener, String symbol, Runnable news) {
        if (symbol.equals(following.get(listener))) {
            news.run();
        }
    }

    private record Account(JsonNode orders, JsonNode positions, Map<String, String> refused, Map<String, Fill> fills, long asOf) {
        Snapshot snapshot(String symbol) {
            return new Snapshot(symbol, SchwabMessages.position(positions, symbol), SchwabMessages.openOrders(orders, symbol),
                    SchwabMessages.ids(orders), refused, fills, asOf);
        }

        AccountDay day(LocalDate date) {
            return AccountDay.of(date, SchwabMessages.entries(orders, refused), SchwabMessages.holdings(positions), asOf);
        }
    }

    @Override
    public Snapshot read(String symbol) throws IOException, InterruptedException {
        return fetch(fills -> {
        }).snapshot(symbol);
    }

    /** On the caller's thread, so reading the position goes on meanwhile. */
    @Override
    public BookedTrades booked(LocalDate first, LocalDate last) throws IOException, InterruptedException {
        String hash = account.hash();
        Instant end = last.plusDays(1).atStartOfDay(FeedInfo.MARKET).toInstant();
        Map<String, JsonNode> found = new LinkedHashMap<>();
        Instant to;
        for (Instant from = first.atStartOfDay(FeedInfo.MARKET).toInstant(); from.isBefore(end); from = to) {
            to = from.plus(PART).isBefore(end) ? from.plus(PART) : end;
            collect(hash, from, to, found);
        }
        return SchwabMessages.booked(found.values(), first, last);
    }

    /** By their numbers, because one from the moment between two parts can be in both. */
    private void collect(String hash, Instant from, Instant to, Map<String, JsonNode> found) throws IOException, InterruptedException {
        if (!found.isEmpty()) {
            Thread.sleep(PAUSE);
        }
        JsonNode some = rest.trades(hash, from, to);
        some.forEach(t -> found.putIfAbsent(t.path("activityId").asString(""), t));
        if (some.size() >= mostTrades) {
            Duration half = Duration.between(from, to).dividedBy(2);
            if (half.toMinutes() < 1) {
                throw new IOException("Schwab has too many trades in one minute to list them all");
            }
            collect(hash, from, from.plus(half), found);
            collect(hash, from.plus(half), to, found);
        }
    }

    /** @param early gets the fills as soon as they are known */
    private Account fetch(Consumer<Map<String, Fill>> early) throws IOException, InterruptedException {
        long asOf = System.nanoTime();
        String hash = account.hash();
        // Orders first: if one fills in between, the position read after it already includes the fill.
        JsonNode orders = orders(hash);
        Map<String, Fill> fills = SchwabMessages.fills(orders);
        early.accept(fills);
        JsonNode positions = rest.account(hash);
        Map<String, String> refused = SchwabMessages.refused(orders);
        refused.replaceAll((id, reason) -> account.hide(reason));
        return new Account(orders, positions, refused, fills, asOf);
    }

    /**
     * All orders that can still matter today. The first time that takes a long list. A new day starts from the list of the
     * day before, which has every order that was still open.
     */
    private JsonNode orders(String hash) throws IOException, InterruptedException {
        LocalDate today = LocalDate.now(FeedInfo.MARKET);
        Recent r = recent;
        boolean known = r != null && r.hash.equals(hash);
        Instant from = known ? r.from : Instant.now().minus(OLDEST);
        JsonNode orders = rest.orders(hash, from);
        if (!known || !r.day.equals(today)) {
            recent = new Recent(hash, today, SchwabMessages.since(orders, today, from));
        }
        return orders;
    }
}
