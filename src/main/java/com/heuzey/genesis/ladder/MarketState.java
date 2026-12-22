package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedEvent;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The newest depth and quote for one symbol. Feed threads write and the UI thread reads.
 * Older values are simply replaced, so a slow screen never falls behind.
 */
public final class MarketState implements DepthListener {

    private final Map<String, Book> books = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong();
    private volatile Top top;
    private volatile Shorting shorting;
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

    public FeedEvent.State state() {
        return state;
    }
}
