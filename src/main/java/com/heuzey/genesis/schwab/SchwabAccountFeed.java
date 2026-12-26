package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.FeedInfo;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Re-reads the position and open orders over REST: on a timer, and at once when {@link #refresh} is called. */
public final class SchwabAccountFeed implements AccountFeed {

    private final SchwabRest rest;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("schwab-account").factory());
    private final AtomicBoolean queued = new AtomicBoolean();
    /** Every listener, with the symbol it follows. */
    private final Map<Listener, String> following = new ConcurrentHashMap<>();
    private final Set<DayListener> days = ConcurrentHashMap.newKeySet();
    private final SchwabAccount account;
    /** Set when only a new login can help, so a rejected login is not sent again and again. Reader thread only. */
    private boolean needsLogin;

    public SchwabAccountFeed(SchwabRest rest, SchwabAccount account) {
        this(rest, account, Duration.ofSeconds(3));
    }

    SchwabAccountFeed(SchwabRest rest, SchwabAccount account, Duration every) {
        this.rest = rest;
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
            Account a = fetch();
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
        return fetch().snapshot(symbol);
    }

    private Account fetch() throws IOException, InterruptedException {
        long asOf = System.nanoTime();
        String hash = account.hash();
        // Orders first: if one fills in between, the position read after it already includes the fill.
        JsonNode orders = rest.orders(hash);
        JsonNode positions = rest.account(hash);
        Map<String, String> refused = SchwabMessages.refused(orders);
        refused.replaceAll((id, reason) -> account.hide(reason));
        return new Account(orders, positions, refused, SchwabMessages.fills(orders), asOf);
    }
}
