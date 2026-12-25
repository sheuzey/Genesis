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
        MadeUpNews.recent("DEMO", now).forEach(news::onHeadline);
        long version = news.version();
        MadeUpNews.recent("DEMO", now).forEach(news::onHeadline);
        assertEquals(version, news.version());
        Headline fresh = MadeUpNews.one("DEMO", "new", 1, now);
        news.onHeadline(fresh);
        List<Headline> all = news.newestFirst();
        assertEquals(fresh, all.getFirst());
        assertEquals(15, all.size());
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
            assertTrue(days.getFirst().time() < from.minus(Duration.ofDays(365)).getEpochSecond());
        }
    }
}
