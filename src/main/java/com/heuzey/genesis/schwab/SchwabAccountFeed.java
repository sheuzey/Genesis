package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountFeed;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Re-reads the position and open orders over REST: on a timer, and at once when {@link #refresh} is called. */
public final class SchwabAccountFeed implements AccountFeed {

    private record Following(String symbol, Listener listener) {
    }

    private final SchwabRest rest;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("schwab-account").factory());
    private final AtomicBoolean queued = new AtomicBoolean();
    private volatile Following following;
    /** Schwab's stand-in for the account number. */
    private String accountHash;
    /** Set when only a new login can help, so a rejected login is not sent again and again. Reader thread only. */
    private boolean needsLogin;

    public SchwabAccountFeed(SchwabRest rest) {
        this(rest, Duration.ofSeconds(3));
    }

    SchwabAccountFeed(SchwabRest rest, Duration every) {
        this.rest = rest;
        reader.scheduleWithFixedDelay(() -> {
            if (!needsLogin) {
                read();
            }
        }, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void follow(String symbol, Listener listener) {
        following = new Following(symbol, listener);
        refresh();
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
        following = null;
        reader.shutdownNow();
    }

    private void read() {
        Following f = following;
        if (f == null) {
            return;
        }
        try {
            needsLogin = false;
            Snapshot snapshot = read(f.symbol);
            if (f == following) {
                f.listener.onSnapshot(snapshot);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            needsLogin = e instanceof SchwabAuth.LoginRequired;
            if (f == following) {
                f.listener.onUnknown(e instanceof IOException && e.getMessage() != null ? e.getMessage() : "could not read the account");
            }
        }
    }

    @Override
    public synchronized Snapshot read(String symbol) throws IOException, InterruptedException {
        long asOf = System.nanoTime();
        if (accountHash == null) {
            accountHash = onlyAccount(rest.accountNumbers());
        }
        // Orders first: if one fills in between, the position read after it already includes the fill.
        JsonNode orders = rest.orders(accountHash);
        JsonNode account = rest.account(accountHash);
        return new Snapshot(symbol, SchwabMessages.position(account, symbol), SchwabMessages.openOrders(orders, symbol), asOf);
    }

    private static String onlyAccount(JsonNode accounts) throws IOException {
        if (accounts.size() != 1) {
            throw new IOException("Genesis needs exactly one Schwab account, but this login has " + accounts.size());
        }
        return accounts.path(0).path("hashValue").asString("");
    }
}
