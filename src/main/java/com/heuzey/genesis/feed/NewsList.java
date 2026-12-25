package com.heuzey.genesis.feed;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The news of one stock. A feed thread fills it and the UI thread reads it. */
public final class NewsList implements NewsFeed.Listener {

    private final Map<String, Headline> headlines = new HashMap<>();
    private FeedEvent.State state;
    private volatile long version;

    @Override
    public synchronized void onHeadline(Headline headline) {
        if (!headline.equals(headlines.put(headline.id(), headline))) {
            version++;
        }
    }

    @Override
    public synchronized void onState(FeedEvent.State newState) {
        state = newState;
        version++;
    }

    /** Goes up with every change. */
    public long version() {
        return version;
    }

    /** Null until the feed says something. */
    public synchronized FeedEvent.State state() {
        return state;
    }

    public synchronized List<Headline> newestFirst() {
        return headlines.values().stream().sorted(Comparator.comparing(Headline::time).reversed().thenComparing(Headline::id)).toList();
    }
}
