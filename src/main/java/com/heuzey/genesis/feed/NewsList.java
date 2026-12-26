package com.heuzey.genesis.feed;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The news of one stock. A feed thread fills it and the UI thread reads it. */
public final class NewsList implements NewsFeed.Listener {

    /** Two sources can bring the same article at slightly different times. Later the same words are a new one. */
    private static final Duration SAME = Duration.ofHours(12);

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

    /** Each article once, if possible the copy that has a story. */
    public synchronized List<Headline> newestFirst() {
        List<Headline> result = new ArrayList<>();
        Map<String, Integer> places = new HashMap<>();
        for (Headline h : headlines.values().stream().sorted(Comparator.comparing(Headline::time).reversed().thenComparing(Headline::id)).toList()) {
            String words = h.title().toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
            Integer place = places.get(words);
            if (place != null && Duration.between(h.time(), result.get(place).time()).compareTo(SAME) < 0) {
                if (result.get(place).story().isEmpty() && !h.story().isEmpty()) {
                    result.set(place, h);
                }
                continue;
            }
            places.put(words, result.size());
            result.add(h);
        }
        return result;
    }
}
