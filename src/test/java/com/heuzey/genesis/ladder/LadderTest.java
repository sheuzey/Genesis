package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LadderTest {

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private static LadderGrid grid(String price, int rows) {
        LadderGrid g = new LadderGrid();
        g.resize(rows);
        g.center(px(price));
        return g;
    }

    @Test
    void pricesAreWholeUnits() {
        assertEquals(1_000_100, px("100.01"));
        assertEquals("100.01", Px.format(1_000_100));
        assertEquals("100.00", Px.format(1_000_000));
        assertEquals("0.1234", Px.format(px("0.1234")));
        assertEquals("10.015", Px.format(px("10.015")));
        assertEquals(1, Px.tick(px("0.9999")));
        assertEquals(100, Px.tick(px("1.00")));
    }

    @Test
    void pricesDescendAroundTheCenter() {
        LadderGrid g = grid("100.00", 21);
        assertEquals(px("100.10"), g.priceAt(0));
        assertEquals(px("100.00"), g.priceAt(10));
        assertEquals(px("99.90"), g.priceAt(20));
        assertEquals(10, g.indexOf(g.rowOf(px("100.00"))));
    }

    @Test
    void zoomedOutBucketsNeverShowABetterPriceThanExists() {
        LadderGrid g = grid("100.00", 21);
        g.zoom(2);
        assertEquals(px("0.05"), g.increment());
        assertEquals(px("100.00"), g.priceAt(10));
        assertEquals(px("99.95"), g.bidRow(px("99.99")) * g.increment());
        assertEquals(px("100.00"), g.bidRow(px("100.00")) * g.increment());
        assertEquals(px("100.05"), g.askRow(px("100.01")) * g.increment());
        assertEquals(px("100.05"), g.askRow(px("100.05")) * g.increment());
        g.zoom(-5);
        assertEquals(px("0.05"), g.increment());
    }

    @Test
    void addsSizesAcrossBooksAndIntoBuckets() {
        Arrival now = Arrival.now();
        List<Book> books = List.of(
                new Book("NYSE_BOOK", "X", List.of(new Level(px("99.99"), 100), new Level(px("99.98"), 200)), List.of(new Level(px("100.01"), 50)), now),
                new Book("NASDAQ_BOOK", "X", List.of(new Level(px("99.99"), 300)), List.of(new Level(px("100.04"), 70)), now));
        LadderGrid g = grid("100.00", 21);
        Depth d = new Depth();
        d.rebuild(books, g);
        assertEquals(400, d.bid(g.bidRow(px("99.99"))));
        assertEquals(200, d.bid(g.bidRow(px("99.98"))));
        assertEquals(0, d.ask(g.askRow(px("99.99"))));
        g.zoom(2);
        d.rebuild(books, g);
        assertEquals(600, d.bid(g.bidRow(px("99.95"))));
        assertEquals(120, d.ask(g.askRow(px("100.05"))));
    }

    @Test
    void neverMovesWhileTheMouseIsOverIt() {
        LadderGrid g = grid("100.00", 20);
        long top = g.priceAt(0);
        assertFalse(g.follow(px("100.03"), false));
        assertFalse(g.follow(px("105.00"), true));
        assertEquals(top, g.priceAt(0));
        assertTrue(g.follow(px("105.00"), false));
        assertEquals(px("105.00"), g.priceAt(10));
    }

    @Test
    void staysWhereItWasScrolledUntilCentered() {
        LadderGrid g = grid("100.00", 20);
        g.scroll(50);
        assertEquals(px("99.50"), g.priceAt(10));
        assertFalse(g.follow(px("100.00"), false));
        assertEquals(px("99.50"), g.priceAt(10));
        g.center(px("100.00"));
        assertTrue(g.following());
        assertEquals(px("100.00"), g.priceAt(10));
    }

    @Test
    void resizingKeepsTheMiddle() {
        LadderGrid g = grid("100.00", 20);
        g.resize(41);
        assertEquals(px("100.00"), g.priceAt(20));
    }

    @Test
    void aBrokenFeedClearsTheDepth() {
        MarketState m = new MarketState();
        m.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        m.onBook(new Book("NYSE_BOOK", "X", List.of(new Level(1, 1)), List.of(), Arrival.now()));
        m.onTop(new Top("X", 1, 2, 1, 0, Arrival.now()));
        assertEquals(1, m.books().size());
        m.onState(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "lost", Instant.now()));
        assertTrue(m.books().isEmpty());
        assertNull(m.top());
        m.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        assertTrue(m.books().isEmpty());
    }

    @Test
    void profitWorksForLongsAndShorts() {
        assertEquals(0, new BigDecimal("46").compareTo(
                Profit.open(new Position(new BigDecimal("200"), new BigDecimal("99.90"), null), px("100.13"))));
        assertEquals(0, new BigDecimal("-23").compareTo(
                Profit.open(new Position(new BigDecimal("-100"), new BigDecimal("99.90"), null), px("100.13"))));
    }
}
