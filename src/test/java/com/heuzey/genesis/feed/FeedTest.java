package com.heuzey.genesis.feed;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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
        List<Headline> all = news.newestFirst();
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
        assertEquals(List.of("AAPL", "AAPL", "BRK.B", "BRK.B"), seen);
        assertEquals("BRK.B", c.symbol().orElseThrow());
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
        assertEquals(List.of(full, before), list.newestFirst());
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
        public void more(String symbol) {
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
        first.listeners.getFirst().onHeadline(headline("1", "2026-01-05T15:00:00Z", "One", ""));
        second.listeners.getFirst().onHeadline(headline("a2", "2026-01-05T14:00:00Z", "Two", ""));
        assertEquals(2, list.newestFirst().size());
        both.more("TEST");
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
