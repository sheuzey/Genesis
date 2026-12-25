package com.heuzey.genesis.feed;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Headlines for the simulated market. They say that they are made up, so nobody takes them for news. */
final class MadeUpNews {

    private static final String[] TITLES = {
            "Made-up headline: %s reports results for the quarter",
            "Made-up headline: %s names a new head of operations and says that the change takes effect at the start of next month, "
                    + "after a handover of several weeks",
            "Made-up headline: analyst changes price target for %s",
            "Made-up headline: %s to speak at a conference",
            "Made-up headline: unusual volume in %s"};
    private static final String[] SOURCES = {"Test Wire", "Test Briefing", "Test Journal"};
    private static final int RECENT = 14;

    private MadeUpNews() {
    }

    static List<Headline> recent(String symbol, Instant now) {
        Random random = new Random(symbol.hashCode());
        List<Headline> all = new ArrayList<>();
        Instant time = now;
        for (int i = 0; i < RECENT; i++) {
            time = time.minus(Duration.ofMinutes(20 + random.nextInt(Math.min(900, 60 * i + 60))));
            all.add(one(symbol, "recent-" + i, i, time));
        }
        return all;
    }

    /** @param number picks the text. Every fourth has no story, as from sources that only send headlines */
    static Headline one(String symbol, String id, int number, Instant time) {
        String title = TITLES[number % TITLES.length].formatted(symbol);
        String story = number % 4 == 3 ? "" : (title + ".\n\n" + "This text is part of the simulated market. ".repeat(8).strip() + "\n\n").repeat(3).strip();
        return new Headline(symbol + "-" + id, time, title, SOURCES[number % SOURCES.length], story, List.of(symbol));
    }
}
