package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The newest depth and quote for one symbol, and whether it is halted. Feed threads write and the UI thread reads.
 * Older values are simply replaced, so a slow screen never falls behind.
 *
 * <p>Schwab only sends its depth and quote about once a second, some 0.3 to 0.4 seconds late (measured 2026-12-28). A trade
 * feed of all exchanges has the same quote within about 15 ms. So the bid, the ask and the last price each come from
 * whichever feed has the newer one by the exchange's own time. If one falls behind or is lost, the other takes over.
 */
public final class MarketState implements DepthListener, TradeListener {

    private final Map<String, Book> books = new ConcurrentHashMap<>();
    /** The quote of each exchange as a book of its own, if the trade feed has them. They are live, so they count instead of the broker's. */
    private final Map<String, Book> venues = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong();
    /** Whether the trade feed has the best quote of the whole market. */
    private final boolean everyExchange;
    /** The broker's own, or null. */
    private Top broker;
    /** From the trade feed, or null. */
    private FeedEvent.Quote quote;
    private FeedEvent.Trade trade;
    private volatile Top top;
    private volatile FeedEvent.Quote live;
    private volatile Shorting shorting;
    private volatile Halt halt;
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
    public void onBook(Book book) {
        books.put(book.source(), book);
        version.incrementAndGet();
    }

    @Override
    public synchronized void onTop(Top newTop) {
        broker = newTop;
        join();
        version.incrementAndGet();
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
            case FeedEvent.Quote q when everyExchange -> {
                boolean same = live != null && Objects.equals(q.bid(), live.bid()) && Objects.equals(q.ask(), live.ask())
                        && q.bidSize() == live.bidSize() && q.askSize() == live.askSize();
                quote = q;
                changed(same);
            }
            case FeedEvent.Trade t when everyExchange && t.setsLast() -> {
                // Trades can be reported out of order.
                if (trade == null || !t.time().isBefore(trade.time())) {
                    trade = t;
                    changed(top != null && top.last() == price(t.price()));
                }
            }
            case FeedEvent.VenueQuote v when everyExchange -> venue(v);
            case FeedEvent.State s when s.status() != FeedEvent.Status.LIVE -> {
                venues.clear();
                quote = null;
                trade = null;
                changed(false);
            }
            default -> {
            }
        }
    }

    private void venue(FeedEvent.VenueQuote v) {
        Book book = new Book(v.venue(), v.symbol(), level(v.bid(), v.bidSize()), level(v.ask(), v.askSize()), v.arrival());
        Book old = book.bids().isEmpty() && book.asks().isEmpty() ? venues.remove(v.venue()) : venues.put(v.venue(), book);
        if (old == null ? venues.containsKey(v.venue()) : !old.bids().equals(book.bids()) || !old.asks().equals(book.asks())) {
            version.incrementAndGet();
        }
    }

    private static List<Level> level(long price, long size) {
        return price > 0 && size > 0 ? List.of(new Level(price, size)) : List.of();
    }

    /** @param same whether it looks the same, so there is nothing to draw */
    private void changed(boolean same) {
        join();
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
            broker = null;
            join();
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

    /** The depth: live from the trade feed if it has it, otherwise the broker's, which is up to a second old. */
    public Collection<Book> books() {
        return isBroken() ? List.of() : venues.isEmpty() ? books.values() : venues.values();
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

    public FeedEvent.State state() {
        return state;
    }
}
