package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The newest depth and quote for one symbol, and whether it is halted. Feed threads write and the UI thread reads.
 * Older values are simply replaced, so a slow screen never falls behind.
 *
 * <p>Schwab only sends its depth and quote about once a second, some 0.3 to 0.4 seconds late (measured 2026-12-28). A trade
 * feed of all exchanges has the same quote within about 15 ms. So the bid, the ask and the last price each come from
 * whichever feed has the newer one by the exchange's own time. If one falls behind or is lost, the other takes over.
 *
 * <p>The depth only comes from Schwab. In a fast market the trade feed's quote is ahead of it, and then the quote wins
 * wherever the two overlap: see {@link #books()}. If Schwab says nothing at all about a price that changed, its depth
 * cannot be trusted any more: see {@link #isDepthLate()}.
 */
public final class MarketState implements DepthListener, TradeListener {

    private final Map<String, Book> books = new ConcurrentHashMap<>();
    /** The same, with the shares of each venue only once. */
    private volatile List<Book> counted = List.of();
    /** Since when Schwab owes a newer quote, in nanoseconds, or null while its quote is like the live one. */
    private volatile Long behindSince;
    private final AtomicLong version = new AtomicLong();
    /** Whether the trade feed has the best quote of the whole market. */
    private final boolean everyExchange;
    /** The broker's own, or null. */
    private Top broker;
    /** From the trade feed, or null. */
    private FeedEvent.Quote quote;
    private FeedEvent.Trade trade;
    private final PriceTrail bidTrail = new PriceTrail();
    private final PriceTrail askTrail = new PriceTrail();
    /** When the last change of the best bid or ask no longer counts against the books, in nanoseconds. */
    private volatile long settles = System.nanoTime();
    private volatile Top top;
    private volatile FeedEvent.Quote live;
    private volatile Shorting shorting;
    private volatile Halt halt;
    private volatile FeedEvent.Limits limits;
    private volatile FeedEvent.State state = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);

    /** With the broker's quotes only. */
    public MarketState() {
        this(false);
    }

    /** @param everyExchange whether the trade feed has the best quote of the whole market. If not, its quotes are not used here */
    public MarketState(boolean everyExchange) {
        this.everyExchange = everyExchange;
    }

    @Override
    public synchronized void onBook(Book book) {
        books.put(book.source(), book);
        counted = SharedVenues.countedOnce(books.values());
        compare(true);
        version.incrementAndGet();
    }

    @Override
    public synchronized void onTop(Top newTop) {
        broker = newTop;
        join();
        compare(true);
        version.incrementAndGet();
    }

    /** @param heard whether Schwab just sent something, which gives it time again for the rest */
    private void compare(boolean heard) {
        boolean differs = live != null && (differs(live.bid(), broker.bid()) || differs(live.ask(), broker.ask()));
        if (!differs) {
            behindSince = null;
        } else if (heard || behindSince == null) {
            behindSince = System.nanoTime();
        }
    }

    /** Nothing can be said where one of them has no price. */
    private static boolean differs(BigDecimal ours, long brokers) {
        return price(ours) > 0 && brokers > 0 && price(ours) != brokers;
    }

    /** Takes the newer bid and ask, and the newer last price. */
    private void join() {
        if (broker == null) {
            top = null;
            live = null;
            return;
        }
        FeedEvent.Quote q = quote != null && isNewer(quote.time(), broker.quoted()) ? quote : null;
        FeedEvent.Trade t = trade != null && isNewer(trade.time(), broker.traded()) ? trade : null;
        live = q;
        top = q == null && t == null ? broker : new Top(broker.symbol(), q == null ? broker.bid() : price(q.bid()), q == null ? broker.ask() : price(q.ask()),
                t == null ? broker.last() : price(t.price()), broker.volume(), broker.quoted(), broker.traded(),
                newest(broker.arrival(), newest(q == null ? null : q.arrival(), t == null ? null : t.arrival())));
    }

    /** Or as new. The broker only gives milliseconds, and the trade feed's time has more digits. */
    private static boolean isNewer(Instant ours, Instant brokers) {
        return ours != null && (brokers == null || !ours.isBefore(brokers));
    }

    private static Arrival newest(Arrival a, Arrival b) {
        return a == null ? b : b == null || a.nanos() - b.nanos() > 0 ? a : b;
    }

    private static long price(BigDecimal p) {
        return p == null ? 0 : Px.of(p);
    }

    @Override
    public void onShorting(Shorting newShorting) {
        shorting = newShorting;
        version.incrementAndGet();
    }

    /** The trade feed knows why and until when, the broker only whether. So the broker counts where the trade feed is wrong or silent. */
    @Override
    public synchronized void onHalted(boolean halted) {
        if (halted != isHalted()) {
            halt = halted ? Halt.unexplained() : Halt.trading(Instant.now());
            version.incrementAndGet();
        }
    }

    @Override
    public synchronized void on(FeedEvent event) {
        switch (event) {
            case FeedEvent.HaltChange h -> {
                halt = h.halt();
                version.incrementAndGet();
            }
            case FeedEvent.Limits l -> {
                limits = l.up() > 0 && l.down() > 0 ? l : null;
                version.incrementAndGet();
            }
            case FeedEvent.Quote q when everyExchange -> {
                boolean same = live != null && Objects.equals(q.bid(), live.bid()) && Objects.equals(q.ask(), live.ask())
                        && q.bidSize() == live.bidSize() && q.askSize() == live.askSize();
                quote = q;
                follow(q);
                changed(same);
            }
            case FeedEvent.Trade t when everyExchange && t.setsLast() -> {
                // Trades can be reported out of order.
                if (trade == null || !t.time().isBefore(trade.time())) {
                    trade = t;
                    changed(top != null && top.last() == price(t.price()));
                }
            }
            case FeedEvent.State s when s.status() != FeedEvent.Status.LIVE -> {
                quote = null;
                trade = null;
                // It does not tell what changes in the meantime.
                limits = null;
                bidTrail.clear();
                askTrail.clear();
                changed(false);
            }
            default -> {
            }
        }
    }

    private void follow(FeedEvent.Quote q) {
        if (q.time() == null) {
            return;
        }
        long now = q.arrival().nanos();
        boolean bidMoved = q.bid() != null && bidTrail.add(price(q.bid()), q.time(), now);
        boolean askMoved = q.ask() != null && askTrail.add(price(q.ask()), q.time(), now);
        if (bidMoved || askMoved) {
            settles = now + PriceTrail.KEPT;
        }
    }

    /** @param same whether it looks the same, so there is nothing to draw */
    private void changed(boolean same) {
        join();
        compare(false);
        if (!same) {
            version.incrementAndGet();
        }
    }

    private boolean isHalted() {
        return halt != null && halt.isOn();
    }

    @Override
    public synchronized void onState(FeedEvent.State newState) {
        state = newState;
        if (isBroken()) {
            // Old depth looks just like live depth, so it must not stay on screen.
            books.clear();
            counted = List.of();
            broker = null;
            join();
            compare(false);
            shorting = null;
        }
        version.incrementAndGet();
    }

    private boolean isBroken() {
        FeedEvent.Status s = state.status();
        return s == FeedEvent.Status.RECONNECTING || s == FeedEvent.Status.FAILED;
    }

    /** Changes whenever anything here does. */
    public long version() {
        return version.get();
    }

    /**
     * The depth, without what the trade feed's quotes show to be out of date. A book loses every bid above the lowest best
     * bid since it was taken, and every ask below the highest best ask: the market went through those prices. If the best
     * price moved at all since then, it also loses its shares at the best price of now, because {@link #live()} has newer ones.
     */
    public Collection<Book> books() {
        return books(System.nanoTime());
    }

    synchronized Collection<Book> books(long now) {
        return isBroken() ? List.of() : counted.stream().map(b -> upToDate(b, now)).toList();
    }

    private Book upToDate(Book b, long now) {
        if (b.time() == null) {
            return b;
        }
        OptionalLong low = bidTrail.since(b.time(), now).min();
        OptionalLong high = askTrail.since(b.time(), now).max();
        if (low.isEmpty() && high.isEmpty()) {
            return b;
        }
        // Only where the quote has shares to show instead.
        long bid = live == null || live.bidSize() <= 0 ? 0 : price(live.bid());
        long ask = live == null || live.askSize() <= 0 ? 0 : price(live.ask());
        return new Book(b.source(), b.symbol(),
                low.isEmpty() ? b.bids() : b.bids().stream().filter(l -> l.price() <= low.getAsLong() && l.price() != bid).toList(),
                high.isEmpty() ? b.asks() : b.asks().stream().filter(l -> l.price() >= high.getAsLong() && l.price() != ask).toList(),
                b.time(), b.arrival());
    }

    /**
     * Whether {@link #books()} may have shares again that it left out at that moment, although no message came. Schwab is
     * silent if a book is the same as before.
     *
     * @param then in nanoseconds
     */
    public boolean settledSince(long then) {
        long at = settles;
        return at - then > 0 && System.nanoTime() - at >= 0;
    }

    /**
     * Whether the best bid or ask changed some seconds ago and Schwab has not said anything since. It sends a change within
     * about a second, so its depth has stopped, although it may still look right.
     */
    public boolean isDepthLate() {
        return isDepthLate(System.nanoTime());
    }

    boolean isDepthLate(long now) {
        Long since = behindSince;
        return since != null && now - since >= PriceTrail.KEPT;
    }

    /** The latest quote, or null if there is none to trust. */
    public Top top() {
        return isBroken() ? null : top;
    }

    /** The trade feed's quote while the bid and ask in {@link #top()} come from it, otherwise null. It is newer than the depth. */
    public FeedEvent.Quote live() {
        return isBroken() ? null : live;
    }

    /** Null while unknown. */
    public Shorting shorting() {
        return isBroken() ? null : shorting;
    }

    /** Null while unknown. It stays when the connection breaks, because a halt does not end with that. */
    public Halt halt() {
        return halt;
    }

    /** The prices at which the stock halts, or null if the exchanges did not send them or they do not apply now. */
    public FeedEvent.Limits limits() {
        return limits;
    }

    public FeedEvent.State state() {
        return state;
    }
}
