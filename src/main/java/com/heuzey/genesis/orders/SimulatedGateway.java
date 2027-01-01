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
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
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
 * It checks orders by itself, without {@link OrderRules}, so a mistake there shows up as a rejection. Only a broker knows whether
 * a stock can be sold short, so nothing but this looks at that.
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
    }

    private record Watch(String symbol, DepthListener listener) {
    }

    /** How long the live quotes of a stock still come after its last order, in nanoseconds. Another order often follows. */
    private static final long LINGER = 60_000_000_000L;

    /** The market of one stock, from the same two feeds and by the same rules as on the ladder. */
    private final class Market implements TradeListener {
        private final String symbol;
        private final MarketState state;
        /** Schwab's newest quote. Every window that shows the stock passes it on. */
        private Top broker;
        /** The quote that the orders last filled from: one of Schwab's, or a live one. */
        private Object used;
        /** Whether the live quotes come too, and until when. Guarded by {@link #markets}. */
        private boolean live;
        private long until;

        Market(String symbol, boolean everyExchange) {
            this.symbol = symbol;
            state = new MarketState(everyExchange);
        }

        void onTop(Top top) {
            boolean filled = false;
            synchronized (this) {
                if (top != broker) {
                    broker = top;
                    state.onTop(top);
                    filled = use();
                }
            }
            if (filled) {
                refresh();
            }
        }

        @Override
        public void on(FeedEvent event) {
            boolean filled;
            synchronized (this) {
                state.on(event);
                // When the live quotes stop, the next one of Schwab counts, and not its last one again.
                filled = !(event instanceof FeedEvent.State) && use();
            }
            if (filled) {
                refresh();
            }
        }

        /** Returns true if it changed any order. */
        private boolean use() {
            Top now = state.top();
            if (now == null) {
                return false;
            }
            Object from = state.live() != null ? state.live() : broker;
            boolean isNew = from != used;
            used = from;
            return quote(now, isNew);
        }
    }

    private final SessionClock clock;
    private final Duration delay;
    private final long mostPerQuote;
    private final Map<String, Working> working = new LinkedHashMap<>();
    /** Every order ever taken, for {@link #find}. */
    private final Map<String, Working> all = new LinkedHashMap<>();
    private final Map<String, Held> holdings = new HashMap<>();
    private final Map<String, DepthListener.Top> quotes = new HashMap<>();
    /** The stocks that a window shows. */
    private final Map<String, Market> markets = new HashMap<>();
    /** Null if it does not have the best quote of the whole market. */
    private volatile TradeFeed trades;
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
    private Runnable beforeNextFind;

    /**
     * @param delay        how long each request takes
     * @param mostPerQuote most shares one order fills per quote, so large orders fill in parts
     */
    public SimulatedGateway(SessionClock clock, Duration delay, long mostPerQuote) {
        this.clock = clock;
        this.delay = delay;
        this.mostPerQuote = mostPerQuote;
        timer.scheduleWithFixedDelay(() -> {
            refresh();
            followOrders(System.nanoTime());
        }, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * The same, and orders also fill from the live quotes of a trade feed of all exchanges. Otherwise they would fill at
     * prices of a second ago, which the ladder does not show any more.
     */
    public DepthFeed watching(DepthFeed inner, TradeFeed live) {
        trades = live.info().hasEveryExchange() ? live : null;
        return watching(inner);
    }

    private Market market(String symbol) {
        synchronized (markets) {
            return markets.computeIfAbsent(symbol, s -> new Market(s, trades != null));
        }
    }

    /** Only stocks with orders need live quotes here. The blotter shows many others. */
    private void follow(String symbol) {
        synchronized (markets) {
            Market m = markets.get(symbol);
            if (m != null && trades != null) {
                m.until = System.nanoTime() + LINGER;
                if (!m.live) {
                    m.live = true;
                    // Says at once what is already known.
                    trades.subscribe(symbol, m);
                }
            }
        }
    }

    /** Follows the stocks that have orders, also if no window showed them for a while, and ends those that had none for long. */
    void followOrders(long now) {
        Set<String> busy = new HashSet<>();
        synchronized (this) {
            working.values().forEach(w -> busy.add(w.request.symbol()));
        }
        busy.forEach(this::follow);
        synchronized (markets) {
            markets.values().stream().filter(m -> !busy.contains(m.symbol) && now - m.until > 0).forEach(this::end);
        }
    }

    private void end(Market m) {
        if (m.live) {
            m.live = false;
            trades.unsubscribe(m);
        }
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
                        market(symbol).onTop(top);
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
                    synchronized (markets) {
                        Market gone = markets.remove(watch.symbol);
                        if (gone != null) {
                            end(gone);
                        }
                    }
                    synchronized (SimulatedGateway.this) {
                        quotes.remove(watch.symbol);
                    }
                }
            }

            @Override
            public boolean isSilent() {
                return inner.isSilent();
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

    /** A quote that has not reached the window yet. */
    void quote(Top top) {
        market(top.symbol()).onTop(top);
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

    synchronized void beforeNextFind(Runnable action) {
        beforeNextFind = action;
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
        follow(r.symbol());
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
    public Optional<String> find(OrderRequest request, Instant sentAt, Set<String> known) {
        Runnable before;
        synchronized (this) {
            before = beforeNextFind;
            beforeNextFind = null;
        }
        if (before != null) {
            before.run();
        }
        synchronized (this) {
            return all.values().stream().filter(w -> w.request.equals(request) && !w.entered.isBefore(sentAt) && !known.contains(w.id))
                    .map(w -> w.id).findFirst();
        }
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

    /**
     * Returns true if any order changed.
     *
     * @param isNew whether the bid and ask are. If not, only the last price is, which can trigger stops. A quote must not fill orders twice
     */
    private synchronized boolean quote(Top top, boolean isNew) {
        quotes.put(top.symbol(), top);
        if (top.last() > 0) {
            lastPrices.put(top.symbol(), Px.toDecimal(top.last()));
        }
        boolean changed = false;
        for (Working w : new ArrayList<>(working.values())) {
            if (isNew || w.request.type() == Type.STOP && !w.triggered) {
                changed |= update(top.symbol(), w);
            }
        }
        return changed;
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
        List<Order> orders = working.values().stream().filter(w -> w.request.symbol().equals(symbol)).map(w -> new Order(w.id,
                w.request.instruction().side(), w.request.instruction().name(), w.request.type().label(), w.request.price(),
                BigDecimal.valueOf(w.remaining), w.request.hours() == Hours.EXT, false)).toList();
        return new Snapshot(symbol, new Position(shares, h.average), orders, Set.copyOf(all.keySet()), Map.of(), fills(), asOf);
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
