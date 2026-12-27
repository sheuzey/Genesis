package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Execution;
import com.heuzey.genesis.feed.AccountDay.Holding;
import com.heuzey.genesis.feed.AccountDay.Status;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.OrderRequest.Type;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * A pretend broker. It fills orders against the quotes on screen and never contacts anyone.
 * It checks the session and short-sale rules by itself, without {@link OrderRules}, so a mistake there shows up as a rejection.
 */
public final class SimulatedGateway implements OrderGateway, AccountFeed {

    private static final class Working {
        final String id;
        final OrderRequest request;
        final Instant entered;
        long remaining;
        final List<Execution> executions = new ArrayList<>();
        Status status = Status.WORKING;
        Instant ended;
        boolean triggered;
        /** Its trading hours have begun, so it expires when they end. */
        boolean started;

        Working(String id, OrderRequest request, Instant entered) {
            this.id = id;
            this.request = request;
            this.entered = entered;
            this.remaining = request.shares();
        }

        Entry entry() {
            return new Entry(id, request.symbol(), request.instruction().name(), request.type().label(), request.price(),
                    request.hours() == Hours.EXT, BigDecimal.valueOf(request.shares()), BigDecimal.valueOf(request.shares() - remaining),
                    List.copyOf(executions), status, entered, ended, "");
        }
    }

    private static final class Held {
        long shares;
        BigDecimal average = BigDecimal.ZERO;
        BigDecimal realized = BigDecimal.ZERO;
    }

    private record Watch(String symbol, DepthListener listener) {
    }

    private final SessionClock clock;
    private final Duration delay;
    private final long mostPerQuote;
    private final Map<String, Working> working = new LinkedHashMap<>();
    /** Every order ever taken, for {@link #find}. */
    private final Map<String, Working> all = new LinkedHashMap<>();
    private final Map<String, Held> holdings = new HashMap<>();
    private final Map<String, DepthListener.Top> quotes = new HashMap<>();
    /** By symbol, also of those that no window shows any more. */
    private final Map<String, BigDecimal> lastPrices = new HashMap<>();
    private final Map<String, DepthListener.Shorting> shorting = new HashMap<>();
    /** Nothing fills in these. */
    private final Set<String> halted = new HashSet<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("simulator").factory());
    /** Every listener, with the symbol it follows. */
    private final Map<Listener, String> following = new ConcurrentHashMap<>();
    private final Set<DayListener> days = ConcurrentHashMap.newKeySet();
    private long lastId;

    // Faults for tests. Each applies to the next request only.
    private Boolean loseNext;
    private String rejectNext;
    private Runnable beforeNextCancel;
    private Runnable beforeNextOrder;

    /**
     * @param delay        how long each request takes
     * @param mostPerQuote most shares one order fills per quote, so large orders fill in parts
     */
    public SimulatedGateway(SessionClock clock, Duration delay, long mostPerQuote) {
        this.clock = clock;
        this.delay = delay;
        this.mostPerQuote = mostPerQuote;
        timer.scheduleWithFixedDelay(this::refresh, 1, 1, TimeUnit.SECONDS);
    }

    /** Passes a depth feed through unchanged, while filling orders from its quotes. */
    public DepthFeed watching(DepthFeed inner) {
        Map<DepthListener, Watch> watches = new ConcurrentHashMap<>();
        return new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                Watch watch = new Watch(symbol, new DepthListener() {
                    @Override
                    public void onBook(Book book) {
                        listener.onBook(book);
                    }

                    @Override
                    public void onTop(Top top) {
                        listener.onTop(top);
                        quote(top);
                    }

                    @Override
                    public void onShorting(Shorting s) {
                        listener.onShorting(s);
                        synchronized (SimulatedGateway.this) {
                            shorting.put(s.symbol(), s);
                        }
                    }

                    @Override
                    public void onHalted(boolean isHalted) {
                        listener.onHalted(isHalted);
                        synchronized (SimulatedGateway.this) {
                            if (isHalted) {
                                halted.add(symbol);
                            } else {
                                halted.remove(symbol);
                            }
                        }
                    }

                    @Override
                    public void onMinute(Bar minute) {
                        listener.onMinute(minute);
                    }

                    @Override
                    public void onState(FeedEvent.State state) {
                        listener.onState(state);
                    }
                });
                watches.put(listener, watch);
                inner.subscribe(symbol, watch.listener);
            }

            @Override
            public void unsubscribe(DepthListener listener) {
                Watch watch = watches.remove(listener);
                if (watch == null) {
                    return;
                }
                inner.unsubscribe(watch.listener);
                if (watches.values().stream().noneMatch(w -> w.symbol.equals(watch.symbol))) {
                    synchronized (SimulatedGateway.this) {
                        quotes.remove(watch.symbol);
                    }
                }
            }

            @Override
            public void close() {
                inner.close();
            }
        };
    }

    /** The next place or replace gets no answer. */
    synchronized void loseNext(boolean arrives) {
        loseNext = arrives;
    }

    synchronized void rejectNext(String reason) {
        rejectNext = reason;
    }

    synchronized void beforeNextCancel(Runnable action) {
        beforeNextCancel = action;
    }

    synchronized void beforeNextOrder(Runnable action) {
        beforeNextOrder = action;
    }

    @Override
    public Result place(OrderRequest request) {
        return take(null, request);
    }

    @Override
    public Result replace(String id, OrderRequest request) {
        return take(id, request);
    }

    private Result take(String replaced, OrderRequest r) {
        pause();
        Runnable before;
        synchronized (this) {
            before = beforeNextOrder;
            beforeNextOrder = null;
        }
        if (before != null) {
            before.run();
        }
        Result result;
        synchronized (this) {
            if (loseNext != null && !loseNext) {
                loseNext = null;
                return new Unknown("Timed out");
            }
            Working old = replaced == null ? null : working.get(replaced);
            String problem = rejectNext != null ? rejectNext
                    : replaced != null && old == null ? "Order is no longer working" : problem(r, old);
            rejectNext = null;
            if (problem != null) {
                return new Rejected(problem);
            }
            end(replaced, Status.REPLACED);
            Working w = new Working("SIM-" + ++lastId, r, clock.now());
            working.put(w.id, w);
            all.put(w.id, w);
            update(r.symbol(), w);
            result = loseNext != null ? new Unknown("Timed out") : new Accepted(w.id);
            loseNext = null;
        }
        refresh();
        return result;
    }

    @Override
    public Result cancel(String id) {
        pause();
        Runnable before;
        synchronized (this) {
            before = beforeNextCancel;
            beforeNextCancel = null;
        }
        if (before != null) {
            before.run();
        }
        synchronized (this) {
            if (!end(id, Status.CANCELLED)) {
                return new Rejected("Order is no longer working");
            }
        }
        refresh();
        return new Accepted(id);
    }

    @Override
    public synchronized Optional<String> find(OrderRequest request, Instant sentAt, Set<String> known) {
        return all.values().stream().filter(w -> w.request.equals(request) && !w.entered.isBefore(sentAt) && !known.contains(w.id))
                .map(w -> w.id).findFirst();
    }

    /** False if it was not working. */
    private boolean end(String id, Status status) {
        Working w = working.remove(id);
        if (w != null) {
            w.status = status;
            w.ended = clock.now();
        }
        return w != null;
    }

    private void pause() {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** What a real broker would turn down. */
    private String problem(OrderRequest r, Working replaced) {
        Session s = clock.session();
        if (r.hours() == Hours.EXT && r.type() != Type.LIMIT) {
            return "Only limit orders are accepted for extended hours";
        }
        if (r.type() != Type.LIMIT && s != Session.REGULAR) {
            return "The market is not open for this order type";
        }
        if (s == Session.UNKNOWN || r.hours() == Hours.EXT && s == Session.CLOSED) {
            return "The market is closed";
        }
        long held = holding(r.symbol()).shares;
        long exiting = working.values().stream().filter(w -> w != replaced && w.request.symbol().equals(r.symbol())
                && w.request.instruction() == r.instruction()).mapToLong(w -> w.remaining).sum();
        return switch (r.instruction()) {
            case BUY -> held < 0 ? "Buy to cover the short position first" : null;
            case SELL -> r.shares() + exiting > held ? "Not enough shares to sell" : null;
            case BUY_TO_COVER -> r.shares() + exiting > -held ? "Not enough short shares to cover" : null;
            case SELL_SHORT -> held > 0 ? "Sell the long position first" : shortProblem(r);
        };
    }

    private String shortProblem(OrderRequest r) {
        DepthListener.Shorting s = shorting.get(r.symbol());
        if (s == null || s.borrow() == DepthListener.Borrow.NONE || s.borrow() == DepthListener.Borrow.UNKNOWN) {
            return "No shares available to borrow";
        }
        DepthListener.Top q = quotes.get(r.symbol());
        boolean above = r.type() == Type.LIMIT && q != null && r.price() > q.bid();
        return Boolean.TRUE.equals(s.restricted()) && !above ? "Short sale restriction in effect" : null;
    }

    void quote(DepthListener.Top top) {
        boolean changed;
        synchronized (this) {
            if (quotes.put(top.symbol(), top) == top) {
                // Another window follows the same symbol. A quote must not fill orders twice.
                return;
            }
            if (top.last() > 0) {
                lastPrices.put(top.symbol(), Px.toDecimal(top.last()));
            }
            changed = false;
            for (Working w : new ArrayList<>(working.values())) {
                changed |= update(top.symbol(), w);
            }
        }
        if (changed) {
            refresh();
        }
    }

    /** Expires an order, or fills it from the latest quote. Returns true if anything changed. */
    private boolean update(String symbol, Working w) {
        DepthListener.Top q = quotes.get(symbol);
        return expire(symbol, w) || q != null && w.request.symbol().equals(symbol)
                && clock.session().fills(w.request.hours()) && !halted.contains(symbol) && fill(w, q);
    }

    private boolean expire(String symbol, Working w) {
        Session s = clock.session();
        if (!w.request.symbol().equals(symbol) || s == Session.UNKNOWN) {
            return false;
        }
        if (s.fills(w.request.hours())) {
            w.started = true;
            return false;
        }
        return w.started && (w.request.hours() == Hours.REG || s == Session.CLOSED) && end(w.id, Status.EXPIRED);
    }

    private boolean fill(Working w, DepthListener.Top q) {
        OrderRequest r = w.request;
        boolean buy = r.instruction().side() == Side.BUY;
        if (r.type() == Type.STOP && !w.triggered) {
            w.triggered = q.last() > 0 && (buy ? q.last() >= r.price() : q.last() <= r.price());
            if (!w.triggered) {
                return false;
            }
        }
        long quote = buy ? q.ask() : q.bid();
        if (quote <= 0 || r.type() == Type.LIMIT && (buy ? quote > r.price() : quote < r.price())) {
            return false;
        }
        Held h = holding(r.symbol());
        long shares = Math.min(w.remaining, mostPerQuote);
        if (!r.instruction().opens()) {
            shares = Math.min(shares, Math.abs(h.shares));
        }
        if (shares <= 0 || r.instruction() == Instruction.BUY && h.shares < 0 || r.instruction() == Instruction.SELL_SHORT && h.shares > 0) {
            // The position changed under it.
            end(w.id, Status.CANCELLED);
            return true;
        }
        apply(h, buy ? shares : -shares, Px.toDecimal(quote));
        w.remaining -= shares;
        w.executions.add(new Execution(BigDecimal.valueOf(shares), Px.toDecimal(quote), clock.now()));
        if (w.remaining == 0) {
            end(w.id, Status.FILLED);
        }
        return true;
    }

    private static void apply(Held h, long change, BigDecimal price) {
        if (h.shares == 0 || Long.signum(h.shares) == Long.signum(change)) {
            BigDecimal cost = h.average.multiply(BigDecimal.valueOf(Math.abs(h.shares))).add(price.multiply(BigDecimal.valueOf(Math.abs(change))));
            h.shares += change;
            h.average = cost.divide(BigDecimal.valueOf(Math.abs(h.shares)), 6, RoundingMode.HALF_UP);
        } else {
            h.realized = h.realized.add(price.subtract(h.average).multiply(BigDecimal.valueOf(-change)));
            h.shares += change;
            if (h.shares == 0) {
                h.average = BigDecimal.ZERO;
            }
        }
    }

    private Held holding(String symbol) {
        return holdings.computeIfAbsent(symbol, s -> new Held());
    }

    @Override
    public synchronized Snapshot read(String symbol) {
        long asOf = System.nanoTime();
        // Only expires orders. Filling here would use the same quote twice.
        new ArrayList<>(working.values()).forEach(w -> expire(symbol, w));
        Held h = holding(symbol);
        BigDecimal shares = BigDecimal.valueOf(h.shares);
        DepthListener.Top q = quotes.get(symbol);
        BigDecimal open = q == null || q.last() == 0 ? BigDecimal.ZERO : Px.toDecimal(q.last()).subtract(h.average).multiply(shares);
        List<Order> orders = working.values().stream().filter(w -> w.request.symbol().equals(symbol)).map(w -> new Order(w.id,
                w.request.instruction().side(), w.request.instruction().name(), w.request.type().label(), w.request.price(),
                BigDecimal.valueOf(w.remaining), w.request.hours() == Hours.EXT, false)).toList();
        return new Snapshot(symbol, new Position(shares, h.average, h.realized.add(open)), orders, Set.copyOf(all.keySet()), Map.of(), fills(), asOf);
    }

    private Map<String, Fill> fills() {
        Map<String, Fill> result = new HashMap<>();
        for (Working w : all.values()) {
            Entry e = w.entry();
            if (e.filled().signum() > 0) {
                result.put(e.id(), new Fill(e.symbol(), e.instruction(), e.filled(), e.ordered(), e.average()));
            }
        }
        return result;
    }

    private synchronized AccountDay day() {
        long asOf = System.nanoTime();
        Map<String, Holding> positions = new HashMap<>();
        holdings.forEach((symbol, p) -> {
            if (p.shares != 0) {
                positions.put(symbol, new Holding(BigDecimal.valueOf(p.shares), lastPrices.get(symbol), null));
            }
        });
        return AccountDay.of(clock.now().atZone(FeedInfo.MARKET).toLocalDate(), all.values().stream().map(Working::entry).toList(), positions, asOf);
    }

    @Override
    public void follow(String symbol, Listener listener) {
        following.put(listener, symbol);
        timer.execute(this::refresh);
    }

    @Override
    public void unfollow(Listener listener) {
        following.remove(listener);
    }

    @Override
    public void followDay(DayListener listener) {
        days.add(listener);
        timer.execute(this::refresh);
    }

    @Override
    public void unfollowDay(DayListener listener) {
        days.remove(listener);
    }

    @Override
    public void refresh() {
        following.forEach((listener, symbol) -> listener.onSnapshot(read(symbol)));
        days.forEach(d -> d.onDay(day()));
    }

    @Override
    public void close() {
        following.clear();
        days.clear();
        timer.shutdownNow();
    }
}
