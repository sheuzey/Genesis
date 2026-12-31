package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Venue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Books of the same stock can overlap: an exchange that is in two of them must not count twice. */
final class SharedVenues {

    private SharedVenues() {
    }

    /** The books without the shares that a newer one of them also has: those of the same venue at the same price. */
    static List<Book> countedOnce(Collection<Book> books) {
        List<Book> newestFirst = new ArrayList<>(books);
        newestFirst.sort(Comparator.comparingLong((Book b) -> b.arrival().nanos()).reversed().thenComparing(Book::source));
        Map<Long, Set<String>> bids = new HashMap<>();
        Map<Long, Set<String>> asks = new HashMap<>();
        return newestFirst.stream().map(b -> new Book(b.source(), b.symbol(), without(b.bids(), bids), without(b.asks(), asks), b.time(), b.arrival())).toList();
    }

    /** @param seen the venues of the newer books by price. Those of this one are added */
    private static List<Level> without(List<Level> levels, Map<Long, Set<String>> seen) {
        List<Level> result = new ArrayList<>(levels.size());
        for (Level level : levels) {
            Set<String> known = seen.getOrDefault(level.price(), Set.of());
            long twice = level.venues().stream().filter(v -> known.contains(v.name())).mapToLong(Venue::size).sum();
            if (twice == 0) {
                result.add(level);
            } else if (twice < level.size()) {
                result.add(new Level(level.price(), level.size() - twice, level.venues()));
            }
        }
        // Only now, because a book can have several entries of one venue at a price, and all of them count.
        for (Level level : levels) {
            level.venues().forEach(v -> seen.computeIfAbsent(level.price(), p -> new HashSet<>()).add(v.name()));
        }
        return result;
    }
}
