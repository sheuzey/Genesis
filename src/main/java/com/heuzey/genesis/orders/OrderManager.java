package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.AccountFeed.Snapshot;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.ladder.AccountState;
import com.heuzey.genesis.ladder.MarketState;
import com.heuzey.genesis.orders.OrderGateway.Accepted;
import com.heuzey.genesis.orders.OrderGateway.Rejected;
import com.heuzey.genesis.orders.OrderGateway.Result;
import com.heuzey.genesis.orders.OrderGateway.Unknown;

import java.math.BigDecimal;
import java.time.Duration;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sends orders and keeps track of them. Every new order passes {@link OrderRules} twice: when it is
 * shown, and again just before it is sent. Public methods return at once and may be used on the UI thread.
 */
public final class OrderManager implements AutoCloseable {

    /** How long things may take. Tests use shorter ones. */
    public record Timing(Duration poll, Duration cancelWait, Duration fillWait, Duration staleAfter, Duration giveUpFinding) {
        public static final Timing NORMAL = new Timing(Duration.ofMillis(300), Duration.ofSeconds(10), Duration.ofSeconds(10),
                Duration.ofSeconds(15), Duration.ofSeconds(10));
        /** Slower than for the simulator: every look at the account is two requests to Schwab. */
        public static final Timing LIVE = new Timing(Duration.ofMillis(500), Duration.ofSeconds(15), Duration.ofSeconds(15),
                Duration.ofSeconds(15), Duration.ofSeconds(30));
    }

    /** How long an accepted order is counted without the broker listing it. */
    private static final long LISTED_WITHIN = 10_000_000_000L;

    public enum Tone {
        INFO, GOOD, BAD
    }

    /** The latest thing worth telling the user. */
    public record Notice(String text, Tone tone) {
    }

    /** One symbol as loaded. Loading again makes a new one, so nothing old can leak in. */
    private static final class View {
        final String symbol;
        final MarketState market;
        final AccountState account = new AccountState();
        /** A closing order is out, and flat has not been confirmed. */
        volatile boolean closing;

        View(String symbol, MarketState market) {
            this.symbol = symbol;
            this.market = market;
        }
    }

    /**
     * An order the account list may not show yet.
     *
     * @param accepted when it was accepted, or null before that
     */
    private record Pending(Order order, String symbol, String replaces, Long accepted) {
    }

    private record Lost(String key, OrderRequest request, Instant sentAt, long since, String replaces, Set<String> before) {
    }

    private final OrderGateway gateway;
    private final AccountFeed account;
    private final OrderRules rules;
    private final SessionClock clock;
    private final OrderLog log;
    private final Timing timing;
    private final String disabled;
    private final RateLimiter limiter = new RateLimiter(120, 20);
    private final ExecutorService sender = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("orders").factory());
    /** For cancels and Flatten, so they never wait behind a slow order. */
    private final ExecutorService urgent = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService finder = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("order-finder").factory());
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, Lost> lost = new ConcurrentHashMap<>();
    private final Set<String> notFound = ConcurrentHashMap.newKeySet();
    private final Set<String> knownIds = ConcurrentHashMap.newKeySet();
    private final Set<String> refusalsTold = ConcurrentHashMap.newKeySet();
    private final AtomicLong keys = new AtomicLong();
    private final AtomicBoolean closingOut = new AtomicBoolean();
    private final AtomicLong changes = new AtomicLong();
    private volatile View view;
    private volatile Notice notice = new Notice("", Tone.INFO);
    private volatile long clickToSent = -1;
    private volatile long roundTrip = -1;

    /** @param disabled why this session cannot trade at all, or null if it can */
    public OrderManager(OrderGateway gateway, AccountFeed account, OrderRules rules, SessionClock clock, OrderLog log,
                        Timing timing, String disabled) {
        this.gateway = gateway;
        this.account = account;
        this.rules = rules;
        this.clock = clock;
        this.log = log;
        this.timing = timing;
        this.disabled = disabled;
        long every = Math.max(20, Math.min(1_000, timing.giveUpFinding.toMillis() / 8));
        finder.scheduleWithFixedDelay(this::findLost, every, every, TimeUnit.MILLISECONDS);
    }

    /** Switches to a symbol. Orders stay blocked until its own quote and order list have arrived. */
    public void load(String symbol, MarketState market) {
        View v = new View(symbol, market);
        view = v;
        say("", Tone.INFO);
        account.follow(symbol, new AccountFeed.Listener() {
            @Override
            public void onSnapshot(Snapshot snapshot) {
                take(v, snapshot);
            }

            @Override
            public void onUnknown(String reason) {
                v.account.onUnknown(reason);
                changes.incrementAndGet();
            }
        });
    }

    private void take(View v, Snapshot s) {
        v.account.onSnapshot(s);
        pending.values().removeIf(p -> p.symbol.equals(s.symbol()) && listed(p, s));
        s.refused().forEach((id, reason) -> {
            if (knownIds.contains(id) && refusalsTold.add(id)) {
                log.write("REFUSED LATER " + id + " " + reason);
                say("Rejected: " + reason, Tone.BAD);
            }
        });
        if (v.closing && s.position().shares().signum() == 0) {
            v.closing = false;
            say(v.symbol + " is flat", Tone.GOOD);
        }
        changes.incrementAndGet();
    }

    /** Whether the account list accounts for an order, so it need not be tracked here any more. */
    private static boolean listed(Pending p, Snapshot s) {
        return p.accepted != null && s != null && s.asOf() > p.accepted
                && (s.listed().contains(p.order.id()) || s.asOf() - p.accepted > LISTED_WITHIN);
    }

    /** Stops following the symbol, and drops clicks that were not sent yet. Orders at the broker stay there. */
    public void unload() {
        view = null;
        account.unfollow();
        changes.incrementAndGet();
    }

    /** Why this is no moment to look away, or null. */
    public String busy() {
        if (closingOut.get()) {
            return "Still closing the position";
        }
        return pending.values().stream().filter(p -> p.accepted == null).findFirst()
                .map(p -> "Still waiting to hear about an order for " + p.symbol).orElse(null);
    }

    // What the screen shows

    public boolean canTrade() {
        return disabled == null;
    }

    public Session session() {
        return clock.session();
    }

    public Snapshot account() {
        View v = view;
        return v == null ? null : v.account.snapshot();
    }

    public String accountUnknown() {
        View v = view;
        return v == null ? "" : v.account.unknown();
    }

    public Notice notice() {
        return notice;
    }

    /** Changes whenever orders, the position or a notice do. */
    public long version() {
        return changes.get();
    }

    /** Open orders, including ones on their way. */
    public List<Order> working() {
        View v = view;
        return v == null ? List.of() : working(v, null);
    }

    /** True if an order got no answer, and could not be found either. The user has to check. */
    public boolean needsCheck() {
        View v = view;
        return v != null && notFound.contains(v.symbol);
    }

    /** The user has checked by hand that the missing order does not exist. */
    public void confirmMissing() {
        View v = view;
        if (v != null && notFound.remove(v.symbol)) {
            Lost l = lost.remove(v.symbol);
            if (l != null) {
                pending.remove(l.key);
                log.write("USER CONFIRMED MISSING " + l.request);
            }
            say("", Tone.INFO);
            account.refresh();
        }
    }

    /** Nanoseconds from click to sending the latest order, or -1. */
    public long clickToSent() {
        return clickToSent;
    }

    /** Nanoseconds the broker took to answer the latest order, or -1. */
    public long roundTrip() {
        return roundTrip;
    }

    /** Things that stay on screen for as long as they are true. */
    public List<String> warnings() {
        View v = view;
        Snapshot s = v == null ? null : v.account.snapshot();
        if (s == null || disabled != null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Position p = s.position();
        Session session = clock.session();
        if (p.shares().signum() != 0 && session != Session.UNKNOWN) {
            Duration left = clock.untilClose();
            boolean stop = s.orders().stream().anyMatch(o -> o.type().startsWith("STP") && !o.extended()
                    && (o.side() == Side.SELL) == (p.shares().signum() > 0));
            if (stop && (left == null || left.compareTo(Duration.ofMinutes(5)) <= 0)) {
                result.add(left == null ? "STOP INACTIVE UNTIL REGULAR HOURS" : "STOP GOES INACTIVE AT THE CLOSE");
            }
        }
        long misfits = s.orders().stream().filter(o -> !OrderRules.fits(o, p)).count();
        if (misfits > 0) {
            result.add(misfits + (misfits == 1 ? " ORDER DOES" : " ORDERS DO") + " NOT FIT THE POSITION");
        }
        return result;
    }

    // New orders

    /** What an action would do now. Fast enough to call for every frame. */
    public Decision decide(Intent intent) {
        View v = view;
        return v == null ? Decision.blocked(intent, "Load a symbol first") : rules.decide(intent, context(v, null, false));
    }

    /** Sends exactly the order that was shown, or nothing. Every call is a new order, however fast they come. */
    public void submit(Decision shown, long clickedAt) {
        View v = view;
        if (v == null || !shown.allowed()) {
            return;
        }
        String key = expect(v, shown);
        sender.execute(() -> send(v, shown, key, clickedAt, false));
    }

    /** Counts an order from the moment it is asked for, so a second click cannot overlook the first. */
    private String expect(View v, Decision d) {
        String key = "new-" + keys.incrementAndGet();
        String replaces = d.intent() instanceof Intent.Move m ? m.orderId() : null;
        pending.put(key, new Pending(order(key, d.request()), v.symbol, replaces, null));
        changes.incrementAndGet();
        return key;
    }

    private static Order order(String id, OrderRequest r) {
        return new Order(id, r.instruction().side(), r.instruction().name(), r.type().label(), r.price(),
                BigDecimal.valueOf(r.shares()), r.hours() == Hours.EXT, false);
    }

    /** Runs on the sender thread, or in Reverse. Returns true if the order was accepted. */
    private boolean send(View v, Decision shown, String key, long clickedAt, boolean reversing) {
        Decision now = v != view ? Decision.blocked(shown.intent(), "The symbol changed")
                : rules.decide(shown.intent(), context(v, key, reversing));
        String problem = now.blocked() != null ? now.blocked()
                : !shown.request().equals(now.request()) ? "The market moved" : null;
        if (problem == null && !limiter.take(false, System.nanoTime())) {
            problem = "Too many orders this minute";
        }
        if (problem != null) {
            drop(key);
            say("Not sent: " + problem, Tone.BAD);
            return false;
        }
        String replaces = shown.intent() instanceof Intent.Move m ? m.orderId() : null;
        if (clickedAt > 0) {
            clickToSent = System.nanoTime() - clickedAt;
        }
        Result result = transmit(v, shown.request(), key, replaces);
        if (result instanceof Accepted) {
            long price = shown.request().price();
            say((replaces == null ? "Sent: " : "Moved: ") + shown.label() + (price > 0 ? " at " + Px.format(price) : ""), Tone.INFO);
        }
        return result instanceof Accepted;
    }

    /** The only place that sends new orders. It sends each one once. */
    private Result transmit(View v, OrderRequest r, String key, String replaces) {
        log.write((replaces == null ? "PLACE " : "REPLACE " + replaces + " ") + r);
        Instant sentAt = clock.now();
        Snapshot last = v.account.snapshot();
        long start = System.nanoTime();
        Result result;
        try {
            result = replaces == null ? gateway.place(r) : gateway.replace(replaces, r);
        } catch (RuntimeException e) {
            result = new Unknown(e.getClass().getSimpleName());
        }
        roundTrip = System.nanoTime() - start;
        log.write("ANSWER " + result);
        switch (result) {
            case Accepted a -> accept(key, a.id(), r, v.symbol, replaces);
            case Rejected j -> {
                drop(key);
                say("Rejected: " + j.reason(), Tone.BAD);
            }
            case Unknown u -> {
                lost.put(v.symbol, new Lost(key, r, sentAt, System.nanoTime(), replaces, last == null ? Set.of() : last.listed()));
                say("No answer about the last order. Checking whether it arrived", Tone.BAD);
            }
        }
        account.refresh();
        return result;
    }

    private void accept(String key, String id, OrderRequest r, String symbol, String replaces) {
        knownIds.add(id);
        pending.put(key, new Pending(order(id, r), symbol, replaces, System.nanoTime()));
        changes.incrementAndGet();
    }

    private void drop(String key) {
        pending.remove(key);
        changes.incrementAndGet();
    }

    /** Looks for orders that got no answer. It only ever reads. */
    private void findLost() {
        lost.forEach((symbol, l) -> {
            try {
                // Orders that were there before this one was sent cannot be it.
                Set<String> others = new HashSet<>(l.before);
                others.addAll(knownIds);
                String id = gateway.find(l.request, l.sentAt, others).orElse(null);
                if (id != null) {
                    log.write("FOUND " + id + " " + l.request);
                    accept(l.key, id, l.request, symbol, l.replaces);
                    lost.remove(symbol, l);
                    notFound.remove(symbol);
                    say("The order did arrive", Tone.INFO);
                    account.refresh();
                } else if (System.nanoTime() - l.since > timing.giveUpFinding.toNanos() && notFound.add(symbol)) {
                    say(symbol + ": the last order cannot be found. Check in thinkorswim that it does not exist", Tone.BAD);
                }
            } catch (Exception e) {
                // Not known yet, so the symbol stays blocked and this runs again.
            }
        });
    }

    // Cancels

    public void cancel(List<Order> orders) {
        for (Order o : orders) {
            if (!o.id().startsWith("new-")) {
                urgent.execute(() -> {
                    switch (cancelOne(o.id())) {
                        case Accepted a -> say("Cancel accepted", Tone.INFO);
                        case Rejected j -> say("Not cancelled: " + j.reason(), Tone.BAD);
                        case Unknown u -> say("No answer about the cancel. Check the ladder, then try again", Tone.BAD);
                    }
                });
            }
        }
    }

    /** @param side null for both */
    public void cancelAll(Side side) {
        cancel(working().stream().filter(o -> side == null || o.side() == side).toList());
    }

    private Result cancelOne(String id) {
        if (disabled != null) {
            return new Rejected(disabled);
        }
        if (!limiter.take(true, System.nanoTime())) {
            return new Rejected("Too many requests this minute");
        }
        log.write("CANCEL " + id);
        Result result;
        try {
            result = gateway.cancel(id);
        } catch (RuntimeException e) {
            result = new Unknown(e.getClass().getSimpleName());
        }
        log.write("ANSWER " + result);
        account.refresh();
        return result;
    }

    // Flatten and Reverse

    /** Cancels everything, then closes the position. */
    public void flatten() {
        closeOut(false);
    }

    /** Flattens, and once that is confirmed opens the same size on the other side. */
    public void reverse() {
        closeOut(true);
    }

    /** Whether Reverse could open the other side, checked before anything is closed. The decision says what it would open. */
    public Decision reverseWouldOpen() {
        View v = view;
        Snapshot s = v == null ? null : v.account.snapshot();
        if (s == null || s.position().shares().signum() == 0) {
            return Decision.blocked(null, "There is no position to reverse");
        }
        OrderRules.Context c = context(v, null, false);
        return rules.decide(opening(v, s.position().shares()), new OrderRules.Context(c.symbol(), c.halted(), c.session(),
                Position.FLAT, List.of(), c.top(), c.shorting()));
    }

    /** Opens as many shares as were held, on the opposite side, meant to fill at once. */
    private Intent opening(View v, BigDecimal was) {
        Side side = was.signum() > 0 ? Side.SELL : Side.BUY;
        long shares = was.abs().longValue();
        return clock.session() == Session.REGULAR ? new Intent.Market(side, shares, Hours.REG)
                : new Intent.Click(side, rules.through(side, v.market.top()), shares, Hours.EXT, true);
    }

    private void closeOut(boolean reverse) {
        View v = view;
        if (v == null || disabled != null) {
            return;
        }
        if (!closingOut.compareAndSet(false, true)) {
            return;
        }
        changes.incrementAndGet();
        urgent.execute(() -> {
            try {
                String problem = closeOut(v, reverse);
                if (problem != null) {
                    say(problem, Tone.BAD);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                say((reverse ? "Reverse" : "Flatten") + " stopped: could not read the account. Check thinkorswim", Tone.BAD);
            } finally {
                closingOut.set(false);
                changes.incrementAndGet();
            }
        });
    }

    /** Returns what went wrong, or null. */
    private String closeOut(View v, boolean reverse) throws Exception {
        // Orders already on their way must land first, or they could fill after the position was read.
        sender.submit(() -> {
        }).get(30, TimeUnit.SECONDS);
        if (lost.containsKey(v.symbol)) {
            return "Cannot close yet: an order got no answer, and might still fill";
        }
        Snapshot s = read(v);
        BigDecimal was = s.position().shares();
        // Find out before cancelling, so a stop is not given up for nothing.
        if (was.signum() != 0 && rules.closing(v.symbol, was, clock.session(), v.market.top()) == null) {
            return cannotClose(v);
        }
        if (reverse) {
            if (was.signum() == 0) {
                return "There is no position to reverse";
            }
            OrderRules.Context c = context(v, null, true);
            Decision d = rules.decide(opening(v, was), new OrderRules.Context(c.symbol(), c.halted(), c.session(), Position.FLAT,
                    List.of(), c.top(), c.shorting()));
            if (!d.allowed()) {
                return "Cannot reverse: " + d.blocked();
            }
        }

        say("Cancelling orders", Tone.INFO);
        long deadline = System.nanoTime() + timing.cancelWait.toNanos();
        Map<String, Long> asked = new HashMap<>();
        // Includes orders the broker accepted but does not list yet.
        List<Order> left = working(v, null);
        while (!left.isEmpty()) {
            if (System.nanoTime() > deadline) {
                return left.size() + " orders could not be cancelled, so nothing was closed";
            }
            for (Order o : left) {
                Long before = asked.get(o.id());
                if (before == null || System.nanoTime() - before > 2_000_000_000L) {
                    asked.put(o.id(), System.nanoTime());
                    // A refusal usually means it just filled. The next read shows what is true.
                    cancelOne(o.id());
                }
            }
            s = read(v);
            left = working(v, null);
            if (!left.isEmpty()) {
                Thread.sleep(timing.poll);
            }
        }

        // Orders are read before the position, so this includes anything that filled during the cancels.
        BigDecimal held = s.position().shares();
        if (held.signum() != 0) {
            Session session = clock.session();
            OrderRequest r = session != Session.REGULAR && v != view ? null : rules.closing(v.symbol, held, session, v.market.top());
            if (r == null) {
                return "Orders are cancelled, but the position is still open. " + cannotClose(v);
            }
            if (r.shares() == 0) {
                return "Less than one share is left. Close it in thinkorswim";
            }
            if (!limiter.take(true, System.nanoTime())) {
                return "Orders are cancelled, but the position is still open. Too many requests this minute";
            }
            say("Closing " + r.shares() + " shares", Tone.INFO);
            String key = "new-" + keys.incrementAndGet();
            pending.put(key, new Pending(order(key, r), v.symbol, null, null));
            v.closing = true;
            Result result = transmit(v, r, key, null);
            if (!(result instanceof Accepted accepted)) {
                v.closing = false;
                return result instanceof Rejected j ? "Still open. The closing order was rejected: " + j.reason() : null;
            }
            deadline = System.nanoTime() + timing.fillWait.toNanos();
            s = read(v);
            while (s.position().shares().signum() != 0) {
                String refused = s.refused().get(accepted.id());
                if (refused != null) {
                    v.closing = false;
                    return "Still open. The closing order was rejected: " + refused;
                }
                if (System.nanoTime() > deadline) {
                    return "NOT FLAT: " + s.position().shares().abs().stripTrailingZeros().toPlainString() + " shares still open"
                            + (s.orders().isEmpty() ? "" : ", closing order still working")
                            + (reverse ? ". The other side was not opened" : "");
                }
                Thread.sleep(timing.poll);
                s = read(v);
            }
        }
        v.closing = false;
        say(v.symbol + " is flat", Tone.GOOD);
        if (reverse) {
            return reopen(v, was);
        }
        return null;
    }

    private String reopen(View v, BigDecimal was) {
        Decision d = v != view ? Decision.blocked(null, "the symbol changed") : rules.decide(opening(v, was), context(v, null, true));
        if (!d.allowed()) {
            return "Flat, but the other side was not opened: " + d.blocked();
        }
        send(v, d, expect(v, d), 0, true);
        return null;
    }

    private String cannotClose(View v) {
        Session s = clock.session();
        return s.fills(Hours.EXT) ? "No quote to price the closing order with"
                : "Nothing can fill now: " + s.label().toLowerCase(java.util.Locale.ROOT);
    }

    private Snapshot read(View v) throws Exception {
        Snapshot s = account.read(v.symbol);
        take(v, s);
        return s;
    }

    // Shared

    /** @param without a pending order to leave out, because it is the one being checked */
    private OrderRules.Context context(View v, String without, boolean closing) {
        Snapshot s = v.account.snapshot();
        Shorting shorting = v.market.shorting();
        return new OrderRules.Context(v.symbol, halted(v, s, closing), clock.session(), s == null ? null : s.position(),
                working(v, without), v.market.top(), shorting);
    }

    private String halted(View v, Snapshot s, boolean closing) {
        if (disabled != null) {
            return disabled;
        }
        if (closingOut.get() && !closing) {
            return "Closing the position";
        }
        if (lost.containsKey(v.symbol)) {
            return "Blocked until the last order is accounted for";
        }
        if (v.market.state().status() != FeedEvent.Status.LIVE) {
            return "The price feed is not connected";
        }
        if (s == null || System.nanoTime() - s.asOf() > timing.staleAfter.toNanos()) {
            return "The position is not known";
        }
        return null;
    }

    private List<Order> working(View v, String without) {
        Snapshot s = v.account.snapshot();
        List<Order> result = new ArrayList<>();
        Set<String> skip = new HashSet<>();
        List<Order> onTheWay = new ArrayList<>();
        pending.forEach((key, p) -> {
            if (key.equals(without) || listed(p, s) || !p.symbol.equals(v.symbol)) {
                return;
            }
            onTheWay.add(p.order);
            skip.add(p.order.id());
            if (p.replaces != null) {
                skip.add(p.replaces);
            }
        });
        if (s != null) {
            s.orders().stream().filter(o -> !skip.contains(o.id())).forEach(result::add);
        }
        result.addAll(onTheWay);
        return result;
    }

    private void say(String text, Tone tone) {
        notice = new Notice(text, tone);
        changes.incrementAndGet();
    }

    @Override
    public void close() {
        finder.shutdownNow();
        sender.shutdown();
        urgent.shutdown();
    }
}
