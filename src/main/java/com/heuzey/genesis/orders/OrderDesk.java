package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Activity;
import com.heuzey.genesis.feed.AccountFeed.Fill;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.OrderManager.Timing;
import com.heuzey.genesis.orders.OrderManager.Tone;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
     * @param closes   true for the order with which Flatten closes the position
     */
    record Pending(Order order, String symbol, String replaces, Long accepted, OrderManager sender, boolean closes) {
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
    private final Object arrivals = new Object();
    /** The broker's number for each order sent from here, by the key it had before. Guarded by {@link #arrivals}. */
    private final Map<String, String> numbers = new HashMap<>();
    /** Orders to cancel once the broker has answered, with the window that asked. Guarded by {@link #arrivals}. */
    private final Map<String, OrderManager> unwanted = new HashMap<>();
    /** When the broker agreed to cancel an order. */
    private final Map<String, Long> cancelled = new ConcurrentHashMap<>();
    private final Set<String> cancelledOnArrival = ConcurrentHashMap.newKeySet();
    private final Set<String> refusalsTold = ConcurrentHashMap.newKeySet();
    private final Set<OrderManager> managers = ConcurrentHashMap.newKeySet();
    /** Shares filled per order, as already told. Null until the account was read once: older fills are no news. */
    private Map<String, BigDecimal> filled;
    /** Fills that the stream told of before the number of their order was known here, by that number. */
    private final Map<String, Fill> early = new HashMap<>();
    /** The numbers in the newest order list. */
    volatile Set<String> listed = Set.of();
    private Activity latest;
    private volatile Runnable onFill = () -> {
    };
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
        OrderManager m = new OrderManager(this);
        managers.add(m);
        return m;
    }

    void closed(OrderManager m) {
        managers.remove(m);
    }

    /** Runs whenever an order in this account fills, wherever it was placed. Once per look at the account, however many filled. */
    public void onFill(Runnable action) {
        onFill = action;
    }

    ExecutorService queue(String symbol) {
        return queues.computeIfAbsent(symbol, s -> Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("orders-" + s).factory()));
    }

    void accept(String key, String id, OrderRequest r, String replaces, OrderManager sender) {
        senders.put(id, sender);
        OrderManager asker;
        synchronized (arrivals) {
            numbers.put(key, id);
            pending.put(key, new Pending(OrderManager.order(id, r), r.symbol(), replaces, System.nanoTime(), sender, false));
            asker = unwanted.remove(key);
        }
        changes.incrementAndGet();
        synchronized (this) {
            if (early.containsKey(id)) {
                tellFills(Map.of(id, early.get(id)), sender);
            }
        }
        if (asker != null) {
            cancelledOnArrival.add(id);
            if (cancelled.containsKey(id)) {
                // The account listed it before its number was known here, and it was cancelled there.
                asker.say("Cancel accepted", Tone.INFO);
            } else {
                asker.cancelNow(id);
            }
        }
    }

    /** Forgets an order that does not exist: it was not sent, was turned down, or never arrived. */
    void drop(String key) {
        Pending p;
        OrderManager asker;
        synchronized (arrivals) {
            p = pending.remove(key);
            asker = unwanted.remove(key);
        }
        changes.incrementAndGet();
        // A move that did not happen leaves the old order working.
        if (asker != null && p != null && p.replaces() != null) {
            asker.cancelNow(p.replaces());
        }
    }

    /**
     * Cancels an order that had no number yet when it was picked. If the broker still has not answered, this happens
     * as soon as it does. Only Flatten's closing order is left alone: stopping it would keep the position open.
     */
    void cancelOnArrival(String key, OrderManager asker) {
        String id;
        synchronized (arrivals) {
            id = numbers.get(key);
            if (id == null) {
                Pending p = pending.get(key);
                if (p == null || p.closes()) {
                    return;
                }
                unwanted.put(key, asker);
                // Said before the broker's answer can be handled, so it never replaces the news of the cancel.
                asker.say("Cancelling as soon as the broker has the order", Tone.INFO);
                return;
            }
        }
        asker.cancelNow(id);
    }

    /** Cancels an order that the account lists. If it is just being moved, that means the one it turns into. */
    void cancelListed(String id, OrderManager asker) {
        synchronized (arrivals) {
            for (Map.Entry<String, Pending> p : pending.entrySet()) {
                if (id.equals(p.getValue().replaces())) {
                    cancelOnArrival(p.getKey(), asker);
                    return;
                }
            }
        }
        asker.cancelNow(id);
    }

    void cancelled(String id) {
        cancelled.put(id, System.nanoTime());
    }

    /** True if a second cancel was bound to fail, because the first has only just worked. */
    boolean justCancelled(String id) {
        Long at = cancelled.get(id);
        return at != null && System.nanoTime() - at < 2_000_000_000L;
    }

    /** True if an order should not be sent any more. */
    boolean isUnwanted(String key) {
        synchronized (arrivals) {
            return unwanted.containsKey(key);
        }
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

    /** Tells about new fills, once for all windows. Each fill goes to the window that sent the order, or else to those on its symbol. */
    synchronized void tellFills(Map<String, Fill> fills, OrderManager reader) {
        early.keySet().removeAll(fills.keySet());
        if (filled == null) {
            filled = new HashMap<>();
            fills.forEach((id, f) -> filled.put(id, f.shares()));
            return;
        }
        Map<OrderManager, List<String>> news = new HashMap<>();
        fills.forEach((id, f) -> {
            BigDecimal before = filled.getOrDefault(id, BigDecimal.ZERO);
            if (f.shares().compareTo(before) > 0) {
                filled.put(id, f.shares());
                String text = describe(f);
                log.write("FILLED " + id + " " + text);
                audience(id, f, reader).forEach(m -> news.computeIfAbsent(m, k -> new ArrayList<>()).add(text));
            }
        });
        if (!news.isEmpty()) {
            news.forEach((m, texts) -> m.say(String.join(", ", texts), Tone.GOOD));
            onFill.run();
        }
    }

    /**
     * Tells about a fill as soon as the stream has it, because the order list takes longer. Only for an order whose number is
     * known: if the stream had a number of its own for it, the list would tell of the same fill again.
     */
    synchronized void onActivity(Activity a, OrderManager reader) {
        // Every window passes on the same one.
        if (a == latest || a.orderId().isEmpty()) {
            return;
        }
        latest = a;
        log.write("STREAM " + a.what() + " " + a.orderId());
        if (a.fill() == null) {
            return;
        }
        if (filled != null && (senders.containsKey(a.orderId()) || listed.contains(a.orderId()))) {
            tellFills(Map.of(a.orderId(), a.fill()), reader);
        } else {
            early.put(a.orderId(), a.fill());
        }
    }

    private Set<OrderManager> audience(String id, Fill f, OrderManager reader) {
        OrderManager sender = senders.get(id);
        if (sender == null) {
            // It can fill before the answer with its number is here.
            sender = pending.values().stream().filter(p -> p.accepted() == null && p.symbol().equals(f.symbol())
                    && p.order().instruction().equals(f.instruction())).map(Pending::sender).findFirst().orElse(null);
        }
        if (sender != null && sender.symbol() != null) {
            return Set.of(sender);
        }
        Set<OrderManager> watching = new HashSet<>(managers);
        watching.removeIf(m -> !f.symbol().equals(m.symbol()));
        return watching.isEmpty() ? Set.of(reader) : watching;
    }

    static String describe(Fill f) {
        Instruction i = Instruction.parse(f.instruction());
        String verb = i != null ? i.done() : f.instruction().startsWith("BUY") ? "Bought" : "Sold";
        return verb + " " + shares(f.shares()) + (f.shares().compareTo(f.ordered()) < 0 ? " of " + shares(f.ordered()) : "") + " " + f.symbol()
                + (f.price() == null ? "" : " at " + Px.format(f.price()));
    }

    static String shares(BigDecimal n) {
        return n.stripTrailingZeros().toPlainString();
    }

    /** Says that an order went out, unless the news that it filled was faster, or it is being cancelled already. */
    synchronized void tellSent(String id, String text, OrderManager sender) {
        if (!cancelledOnArrival.contains(id) && (filled == null || !filled.containsKey(id))) {
            sender.say(text, Tone.INFO);
        }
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
                    if (!cancelledOnArrival.contains(id)) {
                        l.sender.say("The order did arrive", Tone.INFO);
                    }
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
