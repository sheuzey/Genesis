package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.Headline.Kind;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The news of one stock. A feed thread fills it and the UI thread reads it. */
public final class NewsList implements NewsFeed.Listener {

    /** Two sources can bring the same article at slightly different times. Later the same words are a new one. */
    private static final Duration SAME = Duration.ofHours(12);

    private final Map<String, Headline> headlines = new HashMap<>();
    /** How far back each source has come, by what it brings. */
    private final Map<Set<Kind>, Instant> reach = new HashMap<>();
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

    @Override
    public synchronized void onReach(Set<Kind> kinds, Instant since) {
        reach.put(kinds, since);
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

    /** What the sources bring whose older ones would come next in the list, or nothing if all of them are here. */
    public synchronized Set<Kind> ending(Set<Kind> kinds) {
        Instant since = since(kinds);
        Set<Kind> ending = new HashSet<>();
        if (!since.equals(Instant.MIN)) {
            reach.forEach((brings, from) -> {
                if (from.equals(since)) {
                    ending.addAll(brings);
                }
            });
        }
        ending.retainAll(kinds);
        return ending;
    }

    private Instant since(Set<Kind> kinds) {
        return reach.entrySet().stream().filter(e -> !Collections.disjoint(e.getKey(), kinds)).map(Map.Entry::getValue)
                .max(Instant::compareTo).orElse(Instant.MIN);
    }

    /**
     * Each article once, if possible the copy that has a story, and then the one that says that it is a press release.
     * The list ends where one of the sources has more to bring, or its older ones would seem to be missing between those of
     * the others.
     */
    public synchronized List<Headline> newestFirst(Set<Kind> kinds) {
        Instant since = since(kinds);
        List<Headline> result = new ArrayList<>();
        Map<String, Integer> places = new HashMap<>();
        for (Headline h : headlines.values().stream().filter(h -> kinds.contains(h.kind()) && !h.time().isBefore(since))
                .sorted(Comparator.comparing(Headline::time).reversed().thenComparing(Headline::id)).toList()) {
            if (h.kind() == Kind.FILING || h.kind() == Kind.MINOR) {
                // Several insiders can report on the same evening.
                result.add(h);
                continue;
            }
            String words = h.words();
            Integer place = places.get(words);
            if (place != null && Duration.between(h.time(), result.get(place).time()).compareTo(SAME) < 0) {
                if (rank(h) > rank(result.get(place))) {
                    result.set(place, h);
                }
                continue;
            }
            places.put(words, result.size());
            result.add(h);
        }
        return result;
    }

    private static int rank(Headline h) {
        return (h.story().isEmpty() ? 0 : 2) + (h.kind() == Kind.RELEASE ? 1 : 0);
    }
}
