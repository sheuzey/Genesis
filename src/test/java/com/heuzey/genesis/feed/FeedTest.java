package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.Headline.Kind;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FeedTest {

    @Test
    void iexIsOpenFromEightToFiveEasternOnWeekdays() {
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T12:59:59Z")));
        assertTrue(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T13:00:00Z")));
        assertTrue(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T21:59:59Z")));
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T22:00:00Z")));
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-03T17:00:00Z")));
        assertTrue(FeedInfo.TEST.isOpen(Instant.parse("2026-01-03T17:00:00Z")));
    }

    @Test
    void newsIsListedNewestFirstAndOnlyOnce() {
        NewsList news = new NewsList();
        Instant now = Instant.parse("2026-01-05T13:00:00Z");
        MadeUpNews.until("DEMO", now).forEach(news::onHeadline);
        long version = news.version();
        MadeUpNews.until("DEMO", now).forEach(news::onHeadline);
        assertEquals(version, news.version());
        Headline fresh = MadeUpNews.one("DEMO", 121, now);
        news.onHeadline(fresh);
        List<Headline> all = news.newestFirst(Kind.ALL);
        assertEquals(fresh, all.getFirst());
        assertEquals(121, all.size());
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i).time().isBefore(all.get(i - 1).time()));
        }
        assertTrue(all.stream().allMatch(h -> h.title().startsWith("Made-up")));
    }

    @Test
    void theContextCleansSymbolsAndTellsEveryView() {
        SymbolContext c = new SymbolContext();
        List<String> seen = new ArrayList<>();
        c.onChange(seen::add);
        c.onChange(seen::add);
        assertTrue(c.load(" aapl "));
        assertFalse(c.load("AA PL"));
        assertFalse(c.load("123"));
        assertTrue(c.load("brk.b"));
        assertEquals(List.of("AAPL", "AAPL", "BRK/B", "BRK/B"), seen);
        assertTrue(c.load("BRK/B"));
        assertEquals("BRK/B", c.symbol().orElseThrow());
    }

    @Test
    void blankTextClearsTheSymbolOnce() {
        SymbolContext c = new SymbolContext();
        List<String> seen = new ArrayList<>();
        c.onChange(seen::add);
        assertTrue(c.load(""));
        c.load("AAPL");
        assertTrue(c.load("  "));
        assertTrue(c.load(""));
        c.load("MSFT");
        assertEquals(Arrays.asList("AAPL", null, "MSFT"), seen);
    }

    @Test
    void theReplayHistoryEndsWhereItsMarketBegins() throws Exception {
        try (ReplayFeed feed = new ReplayFeed()) {
            Instant from = Instant.now().minus(Duration.ofDays(5));
            List<Bar> minutes = feed.history().minutes("TEST", 1, from);
            assertEquals(100 * Px.DOLLAR, minutes.getLast().close());
            assertTrue(minutes.getFirst().time() >= from.getEpochSecond());
            for (int i = 0; i < minutes.size(); i++) {
                Bar b = minutes.get(i);
                assertTrue(b.low() <= Math.min(b.open(), b.close()) && b.high() >= Math.max(b.open(), b.close()) && b.volume() > 0, b.toString());
                assertTrue(i == 0 || b.time() > minutes.get(i - 1).time() && b.open() == minutes.get(i - 1).close());
            }
            assertEquals(minutes, feed.history().minutes("TEST", 1, from));
            List<Bar> days = feed.history().days("TEST");
            assertTrue(days.getFirst().time() < from.minus(Duration.ofDays(365 * 20)).getEpochSecond());
        }
    }

    @Test
    void theReplayHasOlderCandlesUntilABeginning() throws Exception {
        try (ReplayFeed feed = new ReplayFeed()) {
            PriceHistory history = feed.history();
            Bar next = history.minutes("TEST", 1, Instant.EPOCH).getFirst();
            int pieces = 0;
            for (List<Bar> older; !(older = history.older().older("TEST", 60, Instant.ofEpochSecond(next.time()))).isEmpty(); pieces++) {
                assertTrue(older.getLast().time() < next.time());
                assertEquals(next.open(), older.getLast().close());
                next = older.getFirst();
            }
            assertTrue(pieces > 1 && pieces < 20, pieces + " pieces");
        }
    }

    private static Headline headline(String id, String time, String title, String story) {
        return new Headline(id, Instant.parse(time), title, "", story, List.of(), null);
    }

    @Test
    void anArticleFromTwoSourcesIsListedOnce() {
        NewsList list = new NewsList();
        Headline bare = headline("1", "2026-01-05T15:00:05Z", "TEST Co. reports results", "");
        Headline full = headline("a1", "2026-01-05T15:00:00Z", "Test Co reports  results", "Story");
        Headline before = headline("a0", "2025-10-05T15:00:00Z", "TEST Co. reports results", "Older story");
        List.of(before, bare, full).forEach(list::onHeadline);
        assertEquals(List.of(full, before), list.newestFirst(Kind.ALL));
        Headline release = new Headline("m1", Instant.parse("2026-01-05T14:59:58Z"), "TEST Co. Reports Results", "Business Wire", "All of it", List.of(), null, Kind.RELEASE);
        list.onHeadline(release);
        assertEquals(List.of(release, before), list.newestFirst(Kind.ALL), "the press release itself is better than an article with its words");
        assertEquals(List.of(full, before), list.newestFirst(Set.of(Kind.ARTICLE)));
    }

    @Test
    void theListEndsWhereASourceHasMoreToBring() {
        NewsList list = new NewsList();
        Headline article = headline("1", "2026-01-05T15:00:00Z", "One", "");
        Headline old = headline("2", "2025-01-05T15:00:00Z", "Two", "");
        Headline filing = new Headline("3", Instant.parse("2025-11-05T15:00:00Z"), "Results (8-K)", "SEC", "", List.of(), null, Kind.FILING);
        Headline trade = new Headline("4", Instant.parse("2025-11-04T15:00:00Z"), "Insider trade (Form 4)", "SEC", "", List.of(), null, Kind.MINOR);
        Headline another = new Headline("5", trade.time(), trade.title(), "SEC", "", List.of(), null, Kind.MINOR);
        List.of(article, old, filing, trade, another).forEach(list::onHeadline);
        assertEquals(List.of(article, filing, trade, another, old), list.newestFirst(Kind.ALL), "two trades with the same words are two");
        assertEquals(Set.of(), list.ending(Kind.ALL));
        list.onReach(Set.of(Kind.ARTICLE), article.time());
        list.onReach(Set.of(Kind.FILING, Kind.MINOR), Instant.parse("2025-06-01T00:00:00Z"));
        assertEquals(List.of(article), list.newestFirst(Kind.ALL), "the articles between it and the filing are not here yet");
        assertEquals(Set.of(Kind.ARTICLE), list.ending(Kind.ALL));
        assertEquals(List.of(filing), list.newestFirst(Set.of(Kind.FILING)));
        assertEquals(Set.of(Kind.FILING), list.ending(Set.of(Kind.FILING)));
        list.onReach(Set.of(Kind.ARTICLE), Instant.MIN);
        assertEquals(List.of(article, filing), list.newestFirst(Set.of(Kind.ARTICLE, Kind.FILING)));
        list.onReach(Set.of(Kind.FILING, Kind.MINOR), Instant.MIN);
        assertEquals(5, list.newestFirst(Kind.ALL).size());
        assertEquals(List.of(), list.newestFirst(Set.of()));
    }

    /** Keeps its listeners, for a test to call. */
    private static final class ByHand implements NewsFeed {
        private final List<Listener> listeners = new ArrayList<>();
        private int asked;

        @Override
        public void subscribe(String symbol, Listener listener) {
            listeners.add(listener);
        }

        @Override
        public void unsubscribe(Listener listener) {
            listeners.remove(listener);
        }

        @Override
        public void more(String symbol, Set<Kind> kinds) {
            asked++;
        }

        void state(FeedEvent.Status status, String detail) {
            listeners.forEach(l -> l.onState(new FeedEvent.State(status, detail, Instant.now())));
        }
    }

    @Test
    void twoSourcesOfNewsActAsOne() {
        ByHand first = new ByHand();
        ByHand second = new ByHand();
        NewsFeed both = new JoinedNews(new JoinedNews.Source("Schwab", first), new JoinedNews.Source("Alpaca", second));
        NewsList list = new NewsList();
        both.subscribe("TEST", list);
        second.state(FeedEvent.Status.LIVE, "");
        assertEquals(FeedEvent.Status.CONNECTING, list.state().status(), "the other one has not said anything");
        first.state(FeedEvent.Status.FAILED, "code 11");
        assertEquals(FeedEvent.Status.FAILED, list.state().status());
        assertEquals("Schwab: code 11", list.state().detail());
        second.state(FeedEvent.Status.RECONNECTING, "Alpaca answered HTTP 500 for news");
        assertEquals("Schwab: code 11", list.state().detail());
        first.state(FeedEvent.Status.LIVE, "");
        assertEquals("Alpaca answered HTTP 500 for news", list.state().detail());
        second.state(FeedEvent.Status.LIVE, "");
        assertEquals(FeedEvent.Status.LIVE, list.state().status());
        assertEquals("", list.state().detail());
        second.state(FeedEvent.Status.LIVE, "Alpaca needs a key");
        assertEquals("Alpaca needs a key", list.state().detail(), "a hint is no trouble");
        assertEquals(FeedEvent.Status.LIVE, list.state().status());
        first.listeners.getFirst().onHeadline(headline("1", "2026-01-05T15:00:00Z", "One", ""));
        second.listeners.getFirst().onHeadline(headline("a2", "2026-01-05T14:00:00Z", "Two", ""));
        assertEquals(2, list.newestFirst(Kind.ALL).size());
        both.more("TEST", Kind.ALL);
        assertEquals(2, first.asked + second.asked);
        both.unsubscribe(list);
        assertTrue(first.listeners.isEmpty() && second.listeners.isEmpty());
    }

    @Test
    void markupGoesAndTextStays() {
        assertEquals("a < b and 3 > 2", PlainText.of("a < b and 3 > 2"));
        assertEquals("One\nTwo & \"three\"", PlainText.of("<style>p { color: red }</style><div>One<br/>Two&nbsp;&amp; &quot;<a href=\"x\">three</a>&quot;</div>"));
        assertEquals("A\n\nB", PlainText.of("A\r\n \n\n\n  B  "));
        assertEquals("&lt;", PlainText.of("&amp;lt;"));
        assertEquals("It’s “new” – 5 € &unknown; $1 &#0;", PlainText.of("It&#8217;s &ldquo;new&rdquo; &#x2013; 5&nbsp;&euro; &unknown; $1 &#0;"));
    }
}
