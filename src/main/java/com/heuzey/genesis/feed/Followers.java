package com.heuzey.genesis.feed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everyone who follows one symbol of a trade feed, and what someone who joins later has to hear first. */
public final class Followers {

    private final List<TradeListener> listeners = new ArrayList<>();
    private final Map<String, FeedEvent> venues = new LinkedHashMap<>();
    private FeedEvent state;
    private FeedEvent quote;
    private FeedEvent halt;
    private FeedEvent limits;

    /**
     * @param halt   what is known about a halt, or null
     * @param limits the price limits that apply now, or null
     */
    public Followers(FeedEvent halt, FeedEvent limits) {
        this.halt = halt;
        this.limits = limits;
    }

    public synchronized void add(TradeListener listener) {
        listeners.add(listener);
        for (FeedEvent known : Arrays.asList(state, quote, halt, limits)) {
            if (known != null) {
                listener.on(known);
            }
        }
        venues.values().forEach(listener::on);
    }

    /** Returns true if nobody is left. */
    public synchronized boolean remove(TradeListener listener) {
        listeners.remove(listener);
        return listeners.isEmpty();
    }

    public synchronized void on(FeedEvent event) {
        switch (event) {
            case FeedEvent.State s -> {
                state = s;
                if (s.status() != FeedEvent.Status.LIVE) {
                    quote = null;
                    limits = null;
                    venues.clear();
                }
            }
            case FeedEvent.Quote q -> quote = q;
            case FeedEvent.VenueQuote v -> venues.put(v.venue(), v);
            case FeedEvent.HaltChange h -> halt = h;
            case FeedEvent.Limits l -> limits = l;
            case FeedEvent.Trade t -> {
            }
            case FeedEvent.Correction c -> {
            }
            case FeedEvent.Cancel c -> {
            }
        }
        listeners.forEach(l -> l.on(event));
    }
}
