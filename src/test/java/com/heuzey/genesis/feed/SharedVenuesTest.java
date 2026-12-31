package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Venue;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Schwab sends a book for NYSE and one for Nasdaq, and an exchange can be in both. */
class SharedVenuesTest {

    private static final long PRICE = 100_000;

    private final MarketState m = new MarketState();

    private static Level level(long price, Venue... venues) {
        return new Level(price, List.of(venues).stream().mapToLong(Venue::size).sum(), List.of(venues));
    }

    private void book(String source, List<Level> bids, List<Level> asks) {
        m.onBook(new Book(source, "X", bids, asks, Arrival.now()));
    }

    private long shares(boolean bids, long price) {
        return m.books().stream().flatMap(b -> (bids ? b.bids() : b.asks()).stream()).filter(l -> l.price() == price).mapToLong(Level::size).sum();
    }

    @Test
    void anExchangeInBothBooksCountsOnceWithItsNewestShares() {
        book("NYSE_BOOK", List.of(level(PRICE, new Venue("NYSE", 300), new Venue("ARCX", 200))), List.of());
        book("NASDAQ_BOOK", List.of(level(PRICE, new Venue("NSDQ", 500), new Venue("ARCX", 100))), List.of());
        assertEquals(300 + 500 + 100, shares(true, PRICE));
        book("NYSE_BOOK", List.of(level(PRICE, new Venue("NYSE", 300), new Venue("ARCX", 700))), List.of());
        assertEquals(300 + 700 + 500, shares(true, PRICE));
    }

    @Test
    void aLevelThatOnlyRepeatsDisappears() {
        book("NYSE_BOOK", List.of(), List.of(level(PRICE, new Venue("ARCX", 200)), level(PRICE + 100, new Venue("ARCX", 50))));
        book("NASDAQ_BOOK", List.of(), List.of(level(PRICE, new Venue("ARCX", 200))));
        assertEquals(200, shares(false, PRICE));
        assertEquals(50, shares(false, PRICE + 100), "the other book has nothing at this price");
    }

    @Test
    void differentExchangesSidesAndPricesAllCount() {
        book("NYSE_BOOK", List.of(level(PRICE, new Venue("NYSE", 300))), List.of(level(PRICE + 100, new Venue("NYSE", 40))));
        book("NASDAQ_BOOK", List.of(level(PRICE, new Venue("NSDQ", 500)), level(PRICE - 100, new Venue("NYSE", 9))), List.of());
        assertEquals(800, shares(true, PRICE));
        assertEquals(9, shares(true, PRICE - 100));
        assertEquals(40, shares(false, PRICE + 100));
    }

    @Test
    void severalEntriesOfOneExchangeInABookAllCount() {
        book("NASDAQ_BOOK", List.of(level(PRICE, new Venue("NSDQ", 500), new Venue("NSDQ", 100))), List.of());
        assertEquals(600, shares(true, PRICE));
    }

    @Test
    void withoutNamesEverythingCounts() {
        book("NYSE_BOOK", List.of(new Level(PRICE, 300)), List.of());
        book("NASDAQ_BOOK", List.of(new Level(PRICE, 200)), List.of());
        assertEquals(500, shares(true, PRICE));
    }
}
