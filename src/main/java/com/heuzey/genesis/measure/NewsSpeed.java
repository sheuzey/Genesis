package com.heuzey.genesis.measure;

import com.heuzey.genesis.feed.Headline;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** How long after publication the news arrives, and which source has the same news first. */
final class NewsSpeed {

    /** @param published the earliest time that the source gave, because a later message can name the first publisher */
    private record Seen(Instant published, Instant arrived) {
        Duration delay() {
            return Duration.between(published, arrived);
        }
    }

    private final Instant began;
    /** By source, and then by the words of the headline. */
    private final Map<String, Map<String, Seen>> all = new LinkedHashMap<>();

    /** @param began older news is left out: it could have come before this listened */
    NewsSpeed(Instant began) {
        this.began = began;
    }

    /** Listed even if nothing comes from it. */
    synchronized void expect(String source) {
        all.put(source, new HashMap<>());
    }

    /** A line to show, or null if this is not new. */
    synchronized String add(String source, Headline h, Instant arrived) {
        Map<String, Seen> seen = all.get(source);
        Seen known = seen.get(h.words());
        if (known != null) {
            if (h.time().isBefore(known.published)) {
                seen.put(h.words(), new Seen(h.time(), known.arrived));
            }
            return null;
        }
        Seen first = new Seen(h.time(), arrived);
        seen.put(h.words(), first);
        return h.time().isBefore(began) ? null : seconds(first.delay()) + " late  " + source + "  " + h.title() + " (" + h.source() + ")";
    }

    synchronized String report() {
        StringBuilder text = new StringBuilder();
        all.forEach((source, seen) -> {
            Distribution delays = new Distribution();
            seen.values().stream().filter(s -> !s.published.isBefore(began)).forEach(s -> delays.add(s.delay().toMillis()));
            text.append(source).append(": ").append(delays.size() == 0 ? "nothing was published during this time"
                    : delays.size() + " published during this time. Half were here within " + seconds(delays, 50)
                    + ", nine of ten within " + seconds(delays, 90) + ", the slowest after " + seconds(delays, 100)).append('\n');
        });
        if (all.size() == 2) {
            text.append(both(all.keySet().toArray(String[]::new)));
        }
        return text.toString();
    }

    private String both(String[] names) {
        Distribution apart = new Distribution();
        int firstWins = 0;
        for (Map.Entry<String, Seen> e : all.get(names[0]).entrySet()) {
            Seen other = all.get(names[1]).get(e.getKey());
            if (other != null && !e.getValue().published.isBefore(began)) {
                Duration ahead = Duration.between(e.getValue().arrived, other.arrived);
                firstWins += ahead.isPositive() ? 1 : 0;
                apart.add(ahead.abs().toMillis());
            }
        }
        return apart.size() == 0 ? "No headline came from both.\n"
                : "From both: " + apart.size() + ". " + names[0] + " was first with " + firstWins + ", " + names[1] + " with " + (apart.size() - firstWins)
                + ". Typically " + seconds(apart, 50) + " apart\n";
    }

    private static String seconds(Distribution millis, int percentile) {
        return seconds(Duration.ofMillis(millis.percentile(percentile)));
    }

    private static String seconds(Duration d) {
        return String.format(Locale.US, "%.1f s", d.toMillis() / 1000.0);
    }
}
