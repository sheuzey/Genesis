package com.heuzey.genesis.tape;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.TradeListener;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Carries events from the feed threads to the UI thread. It has no size limit, so nothing is dropped. */
public final class TapeInbox implements TradeListener {

    private final Queue<FeedEvent> queue = new ConcurrentLinkedQueue<>();
    private final AtomicLong tradesReceived = new AtomicLong();

    @Override
    public void on(FeedEvent event) {
        if (event instanceof FeedEvent.Trade) {
            tradesReceived.incrementAndGet();
        }
        queue.add(event);
    }

    /** Hands over everything waiting. Returns how many events there were. */
    public int drain(Consumer<FeedEvent> to) {
        int count = 0;
        for (FeedEvent e = queue.poll(); e != null; e = queue.poll()) {
            to.accept(e);
            count++;
        }
        return count;
    }

    public long tradesReceived() {
        return tradesReceived.get();
    }
}
