package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.orders.OrderManager.Timing;
import com.heuzey.genesis.orders.OrderManager.Tone;

import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One broker account, shared by the {@link OrderManager} of every window. The request limit, orders on their
 * way and orders without an answer are kept here, so two windows on the same stock cannot overlook each other.
 */
public final class OrderDesk implements AutoCloseable {

    /**
     * An order the account list may not show yet.
     *
     * @param accepted when it was accepted, or null before that
     * @param sender   the window it came from
     */
    record Pending(Order order, String symbol, String replaces, Long accepted, OrderManager sender) {
    }

    /** @param before orders that were there when it was sent, so none of them can be it */
    record Lost(String key, OrderRequest request, Instant sentAt, long since, String replaces, Set<String> before, OrderManager sender) {
    }

    final OrderGateway gateway;
    final AccountFeed account;
    final OrderRules rules;
    final SessionClock clock;
    final OrderLog log;
    final Timing timing;
    final String disabled;
    final RateLimiter limiter = new RateLimiter(120, 20);
    /** For cancels and Flatten, so they never wait behind a slow order. */
    final ExecutorService urgent = Executors.newVirtualThreadPerTaskExecutor();
    final Map<String, Pending> pending = new ConcurrentHashMap<>();
    /** By symbol. */
    final Map<String, Lost> lost = new ConcurrentHashMap<>();
    /** Symbols whose lost order could not be found. */
    final Set<String> notFound = ConcurrentHashMap.newKeySet();
    /** Symbols with a Flatten or Reverse under way. */
    final Set<String> closing = ConcurrentHashMap.newKeySet();
    final AtomicLong keys = new AtomicLong();
    final AtomicLong changes = new AtomicLong();
    /** Every order accepted here, with the window that sent it. */
    private final Map<String, OrderManager> senders = new ConcurrentHashMap<>();
    private final Set<String> refusalsTold = ConcurrentHashMap.newKeySet();
    /** One queue per symbol keeps its orders in the order they were clicked, without holding up other symbols. */
    private final Map<String, ExecutorService> queues = new ConcurrentHashMap<>();
    private final ScheduledExecutorService finder = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("order-finder").factory());

    /** @param disabled why nothing can be traded at all, or null if it can */
    public OrderDesk(OrderGateway gateway, AccountFeed account, OrderRules rules, SessionClock clock, OrderLog log,
                     Timing timing, String disabled) {
        this.gateway = gateway;
        this.account = account;
        this.rules = rules;
        this.clock = clock;
        this.log = log;
        this.timing = timing;
        this.disabled = disabled;
        long every = Math.max(20, Math.min(1_000, timing.giveUpFinding().toMillis() / 8));
        finder.scheduleWithFixedDelay(this::findLost, every, every, TimeUnit.MILLISECONDS);
    }

    /** A manager for one window. */
    public OrderManager manager() {
        return new OrderManager(this);
    }

    ExecutorService queue(String symbol) {
        return queues.computeIfAbsent(symbol, s -> Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("orders-" + s).factory()));
    }

    void accept(String key, String id, OrderRequest r, String replaces, OrderManager sender) {
        senders.put(id, sender);
        pending.put(key, new Pending(OrderManager.order(id, r), r.symbol(), replaces, System.nanoTime(), sender));
        changes.incrementAndGet();
    }

    /**
     * Tells the window that sent an order if the broker turned it down after accepting it. One reader at a time:
     * Flatten reads too, and its own "Still open" message must come after this one, not be replaced by it.
     */
    synchronized void tellRefusals(Map<String, String> refused) {
        refused.forEach((id, reason) -> {
            OrderManager sender = senders.get(id);
            if (sender != null && refusalsTold.add(id)) {
                log.write("REFUSED LATER " + id + " " + reason);
                sender.say("Rejected: " + reason, Tone.BAD);
            }
        });
    }

    /** Looks for orders that got no answer. It only ever reads. */
    private void findLost() {
        lost.forEach((symbol, l) -> {
            try {
                Set<String> others = new HashSet<>(l.before);
                others.addAll(senders.keySet());
                String id = gateway.find(l.request, l.sentAt, others).orElse(null);
                if (id != null) {
                    log.write("FOUND " + id + " " + l.request);
                    accept(l.key, id, l.request, l.replaces, l.sender);
                    lost.remove(symbol, l);
                    notFound.remove(symbol);
                    l.sender.say("The order did arrive", Tone.INFO);
                    account.refresh();
                } else if (System.nanoTime() - l.since > timing.giveUpFinding().toNanos() && notFound.add(symbol)) {
                    l.sender.say(symbol + ": the last order cannot be found. Check in thinkorswim that it does not exist", Tone.BAD);
                }
            } catch (Exception e) {
                // Not known yet, so the symbol stays blocked and this runs again.
            }
        });
    }

    @Override
    public void close() {
        finder.shutdownNow();
        queues.values().forEach(ExecutorService::shutdown);
        urgent.shutdown();
    }
}
