package com.heuzey.genesis.feed;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Headlines for the simulated market. They say that they are made up, so nobody takes them for news. */
final class MadeUpNews {

    private static final String[] TITLES = {
            "Made-up headline %d: %s reports results for the quarter",
            "Made-up headline %d: %s names a new head of operations and says that the change takes effect at the start of next month, "
                    + "after a handover of several weeks",
            "Made-up headline %d: analyst changes price target for %s",
            "Made-up headline %d: %s to speak at a conference",
            "Made-up headline %d: unusual volume in %s"};
    private static final String[] SOURCES = {"Test Wire", "Test Briefing", "Test Journal"};
    private static final URI PAGE = URI.create("https://example.com/");
    /** How many there are at the start, and how many of them come at once. */
    static final int ALL = 120;
    static final int AT_ONCE = 14;

    private MadeUpNews() {
    }

    /** All of them, newest first. */
    static List<Headline> until(String symbol, Instant now) {
        Random random = new Random(symbol.hashCode());
        List<Headline> all = new ArrayList<>();
        Instant time = now;
        for (int i = 0; i < ALL; i++) {
            time = time.minus(Duration.ofMinutes(20 + random.nextInt(Math.min(900, 60 * i + 60))));
            all.add(one(symbol, ALL - i, time));
        }
        return all;
    }

    /** @param number picks the text. Every fourth only has a link, as from sources that send no stories */
    static Headline one(String symbol, int number, Instant time) {
        if (number % 6 == 2) {
            boolean minor = number % 4 == 0;
            return new Headline(symbol + "-" + number, time, "Made-up filing " + number + ": " + (minor ? "Insider trade (Form 4)" : "Results; Investor information (8-K)"),
                    "Test filings", "", List.of(symbol), PAGE, minor ? Headline.Kind.MINOR : Headline.Kind.FILING);
        }
        boolean release = number % 6 == 5;
        String title = TITLES[number % TITLES.length].formatted(number, symbol);
        boolean bare = number % 4 == 1;
        String story = bare ? "" : (title + ".\n\n" + "This text is part of the simulated market. ".repeat(8).strip() + "\n\n").repeat(3).strip();
        return new Headline(symbol + "-" + number, time, title, SOURCES[number % SOURCES.length], story, List.of(symbol), bare ? PAGE : null,
                release ? Headline.Kind.RELEASE : Headline.Kind.ARTICLE);
    }
}
