package com.heuzey.genesis.feed;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** News for the simulated market, with a new headline now and then. They say that they are made up, so nobody takes them for news. */
final class MadeUpNews implements NewsFeed {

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
    private static final int ALL = 120;
    private static final int AT_ONCE = 14;
    private static final Duration EVERY = Duration.ofSeconds(30);

    /** What one listener gets. */
    private static final class Reader {
        private final String symbol;
        private final Listener listener;
        private final List<Headline> older;
        private int sent;
        private int added;

        Reader(String symbol, Listener listener) {
            this.symbol = symbol;
            this.listener = listener;
            older = until(symbol, Instant.now());
        }

        void begin() {
            listener.onState(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
            more();
        }

        void more() {
            int end = Math.min(older.size(), sent + AT_ONCE);
            older.subList(sent, end).forEach(listener::onHeadline);
            sent = end;
            listener.onReach(Headline.Kind.ALL, sent == older.size() ? Instant.MIN : older.get(sent - 1).time());
        }

        void add() {
            added++;
            listener.onHeadline(one(symbol, ALL + added, Instant.now()));
        }
    }

    private final ScheduledExecutorService timer;
    // Used on the timer thread only.
    private final Map<Listener, Reader> readers = new HashMap<>();
    private boolean adding;

    /** @param timer has one thread, which all of this runs on */
    MadeUpNews(ScheduledExecutorService timer) {
        this.timer = timer;
    }

    @Override
    public void subscribe(String symbol, Listener listener) {
        timer.execute(() -> {
            if (!adding) {
                adding = true;
                timer.scheduleAtFixedRate(() -> readers.values().forEach(Reader::add), EVERY.toMillis(), EVERY.toMillis(), TimeUnit.MILLISECONDS);
            }
            Reader reader = new Reader(symbol, listener);
            readers.put(listener, reader);
            reader.begin();
        });
    }

    @Override
    public void unsubscribe(Listener listener) {
        timer.execute(() -> readers.remove(listener));
    }

    @Override
    public void more(String symbol, Set<Headline.Kind> kinds) {
        timer.execute(() -> readers.values().stream().filter(r -> r.symbol.equals(symbol)).forEach(Reader::more));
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
            String about = minor ? "Insider trade (Form 4)" : "Results; Investor information (8-K)";
            return new Headline(symbol + "-" + number, time, "Made-up filing " + number + ": " + about,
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
