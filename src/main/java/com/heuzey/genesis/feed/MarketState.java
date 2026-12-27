package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The newest depth and quote for one symbol, and whether it is halted. Feed threads write and the UI thread reads.
 * Older values are simply replaced, so a slow screen never falls behind.
 */
public final class MarketState implements DepthListener, TradeListener {

    private final Map<String, Book> books = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong();
    private volatile Top top;
    private volatile Shorting shorting;
    private volatile Halt halt;
    private volatile FeedEvent.State state = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);

    @Override
    public void onBook(Book book) {
        books.put(book.source(), book);
        version.incrementAndGet();
    }

    @Override
    public void onTop(Top newTop) {
        top = newTop;
        version.incrementAndGet();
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
        if (event instanceof FeedEvent.HaltChange h) {
            halt = h.halt();
            version.incrementAndGet();
        }
    }

    private boolean isHalted() {
        return halt != null && halt.isOn();
    }

    @Override
    public void onState(FeedEvent.State newState) {
        state = newState;
        if (isBroken()) {
            // Old depth looks just like live depth, so it must not stay on screen.
            books.clear();
            top = null;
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

    public Collection<Book> books() {
        return isBroken() ? List.of() : books.values();
    }

    /** The latest quote, or null if there is none to trust. */
    public Top top() {
        return isBroken() ? null : top;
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
