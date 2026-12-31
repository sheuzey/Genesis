package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Schwab's quote comes about once a second, and the trade feed's at once. */
class LiveQuoteTest {

    private static final Instant T = Instant.parse("2026-12-28T18:47:16Z");

    private final MarketState m = new MarketState(true);

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private void schwab(int millis, String bid, String ask, String last) {
        m.onTop(new Top("X", px(bid), px(ask), px(last), 1_000, T.plusMillis(millis), T.plusMillis(millis), Arrival.now()));
    }

    private static FeedEvent.Quote quote(int millis, String bid, long bidSize, String ask, long askSize) {
        return new FeedEvent.Quote("X", new BigDecimal(bid), new BigDecimal(ask), bidSize, askSize, T.plusMillis(millis), Arrival.now());
    }

    private void trade(int millis, String price, boolean setsLast) {
        m.on(new FeedEvent.Trade("X", millis, "Q", new BigDecimal(price), BigDecimal.TEN, T.plusMillis(millis), Arrival.now(), setsLast));
    }

    private void shows(String bid, String ask, String last) {
        Top top = m.top();
        assertEquals(List.of(px(bid), px(ask), px(last)), List.of(top.bid(), top.ask(), top.last()));
    }

    @Test
    void theNewerQuoteCounts() {
        schwab(0, "10.00", "10.02", "10.01");
        shows("10.00", "10.02", "10.01");
        m.on(quote(300, "10.03", 40, "10.05", 80));
        shows("10.03", "10.05", "10.01");
        assertEquals(1_000, m.top().volume(), "only Schwab has it");

        // Schwab's next batch is from before that quote.
        schwab(200, "10.01", "10.03", "10.02");
        shows("10.03", "10.05", "10.02");

        // The trade feed has fallen behind.
        schwab(900, "10.06", "10.08", "10.07");
        shows("10.06", "10.08", "10.07");
        assertNull(m.live());
    }

    @Test
    void theSameQuoteFromBothCountsAsLive() {
        schwab(5, "10.00", "10.02", "10.01");
        m.on(new FeedEvent.Quote("X", new BigDecimal("10.00"), new BigDecimal("10.02"), 40, 40, T.plusNanos(5_903_172), Arrival.now()));
        assertNotNull(m.live(), "Schwab leaves out the part after the milliseconds");
    }

    @Test
    void theLastPriceIsLiveToo() {
        schwab(0, "10.00", "10.02", "10.01");
        trade(100, "10.02", true);
        shows("10.00", "10.02", "10.02");
        trade(200, "9.50", false);
        trade(50, "9.90", true);
        shows("10.00", "10.02", "10.02");
        schwab(150, "10.00", "10.02", "10.00");
        shows("10.00", "10.02", "10.00");
    }

    @Test
    void schwabTakesOverWhenTheTradeFeedIsLost() {
        schwab(0, "10.00", "10.02", "10.01");
        m.on(quote(300, "10.03", 40, "10.05", 80));
        trade(300, "10.04", true);
        long before = m.version();
        m.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "gone"));
        shows("10.00", "10.02", "10.01");
        assertEquals(before + 1, m.version(), "the ladder has to draw it");
    }

    @Test
    void withoutSchwabThereIsNoQuoteToTradeOn() {
        m.on(quote(300, "10.03", 40, "10.05", 80));
        assertNull(m.top());
        schwab(0, "10.00", "10.02", "10.01");
        shows("10.03", "10.05", "10.01");
        m.onState(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "gone"));
        assertNull(m.top());
        assertNull(m.live());
    }

    @Test
    void theQuoteOfOneExchangeIsNotUsed() {
        MarketState iex = new MarketState(FeedInfo.IEX.hasEveryExchange());
        iex.onTop(new Top("X", px("10.00"), px("10.02"), px("10.01"), 0, Arrival.now()));
        iex.on(quote(300, "9.80", 40, "10.40", 80));
        assertEquals(px("10.00"), iex.top().bid());
        assertNull(iex.live());
    }

    @Test
    void aQuoteThatLooksTheSameDrawsNothing() {
        schwab(0, "10.00", "10.02", "10.01");
        m.on(quote(300, "10.03", 40, "10.05", 80));
        long before = m.version();
        m.on(quote(400, "10.03", 40, "10.05", 80));
        assertEquals(before, m.version());
        m.on(quote(500, "10.03", 40, "10.05", 120));
        assertEquals(before + 1, m.version());
    }

    // The depth is older than the quote

    private final LadderGrid grid = new LadderGrid();
    private final Depth depth = new Depth();
    private final List<Book> books = List.of(
            new Book("NYSE_BOOK", "X", List.of(new Level(px("10.02"), 300), new Level(px("10.01"), 200)), List.of(new Level(px("10.03"), 100), new Level(px("10.05"), 500)), Arrival.now()),
            new Book("NASDAQ_BOOK", "X", List.of(new Level(px("10.02"), 50)), List.of(new Level(px("10.04"), 70)), Arrival.now()));

    private void bids(long at02, long at01, long at00) {
        assertEquals(List.of(at02, at01, at00), List.of(depth.bid(grid.bidRow(px("10.02"))), depth.bid(grid.bidRow(px("10.01"))), depth.bid(grid.bidRow(px("10.00")))));
    }

    private void asks(long at02, long at03, long at04, long at05) {
        assertEquals(List.of(at02, at03, at04, at05), List.of(depth.ask(grid.askRow(px("10.02"))), depth.ask(grid.askRow(px("10.03"))),
                depth.ask(grid.askRow(px("10.04"))), depth.ask(grid.askRow(px("10.05")))));
    }

    @Test
    void pricesThatTheMarketHasLeftDisappear() {
        depth.rebuild(books, grid, null);
        bids(350, 200, 0);
        asks(0, 100, 70, 500);

        // It fell: the bids at 10.02 are gone, and someone new sells there.
        depth.rebuild(books, grid, quote(0, "10.01", 40, "10.02", 120));
        bids(0, 200, 0);
        asks(120, 100, 70, 500);

        // It rose.
        depth.rebuild(books, grid, quote(0, "10.03", 40, "10.05", 40));
        assertEquals(40, depth.bid(grid.bidRow(px("10.03"))));
        bids(350, 200, 0);
        asks(0, 0, 0, 500);
    }

    @Test
    void theBestPriceNeverShowsLessThanTheQuoteAndNeverAddsItTwice() {
        depth.rebuild(books, grid, quote(0, "10.02", 400, "10.03", 40));
        bids(400, 200, 0);
        asks(0, 100, 70, 500);
    }

    @Test
    void aSideWithoutAQuoteKeepsItsDepth() {
        depth.rebuild(books, grid, new FeedEvent.Quote("X", null, new BigDecimal("10.04"), 0, 40, T, Arrival.now()));
        bids(350, 200, 0);
        asks(0, 0, 70, 500);
    }

    // The same, with what the quote did since Schwab took the depth

    /** The books from above, as Schwab took them at that moment. */
    private void booksOf(int millis) {
        books.forEach(b -> m.onBook(new Book(b.source(), b.symbol(), b.bids(), b.asks(), T.plusMillis(millis), Arrival.now())));
    }

    private void draw() {
        depth.rebuild(m.books(), grid, m.live());
    }

    @Test
    void whileTheQuoteStandsTheDepthOfAllExchangesShows() {
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        booksOf(0);
        m.on(quote(200, "10.02", 60, "10.03", 80));
        draw();
        bids(350, 200, 0);
        asks(0, 100, 70, 500);
    }

    @Test
    void sharesThatTheMarketWentThroughDoNotComeBackWithThePrice() {
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        booksOf(0);
        // Down through two prices and up again, all before Schwab's next batch.
        m.on(quote(100, "10.00", 30, "10.01", 30));
        m.on(quote(200, "10.02", 60, "10.03", 80));
        draw();
        bids(60, 0, 0);
        asks(0, 80, 70, 500);

        // The same upwards.
        m.on(quote(300, "10.04", 30, "10.05", 30));
        m.on(quote(400, "10.02", 60, "10.03", 80));
        draw();
        asks(0, 80, 0, 500);
    }

    @Test
    void theQuoteReplacesTheOldSharesAtItsPrice() {
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        booksOf(0);
        m.on(quote(100, "10.01", 40, "10.03", 40));
        draw();
        bids(0, 40, 0);
        asks(0, 100, 70, 500);

        m.on(quote(200, "10.03", 40, "10.05", 90));
        draw();
        asks(0, 0, 0, 90);
    }

    @Test
    void theDepthThatComesLateIsMeasuredByItsOwnTime() {
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        m.on(quote(300, "10.00", 30, "10.01", 30));
        m.on(quote(500, "10.02", 60, "10.03", 80));
        // Taken before all that, although it arrives after it.
        booksOf(200);
        draw();
        bids(60, 0, 0);
        // And this one after it.
        booksOf(600);
        draw();
        bids(350, 200, 0);
        asks(0, 100, 70, 500);
    }

    @Test
    void aBookThatSchwabDoesNotReplaceIsRightAgain() {
        long now = System.nanoTime();
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        booksOf(0);
        assertFalse(m.settledSince(now));
        m.on(quote(100, "10.00", 30, "10.01", 30));
        m.on(quote(200, "10.02", 60, "10.03", 80));
        assertFalse(m.settledSince(now), "too soon");
        depth.rebuild(m.books(System.nanoTime() + PriceTrail.KEPT), grid, m.live());
        bids(350, 200, 0);
        asks(0, 100, 70, 500);
    }

    @Test
    void theLadderHearsWhenTheDepthIsRightAgain() {
        long now = System.nanoTime();
        long then = now - PriceTrail.KEPT - 1;
        for (String bid : List.of("10.02", "10.01")) {
            m.on(new FeedEvent.Quote("X", new BigDecimal(bid), new BigDecimal("10.03"), 40, 40, T, new Arrival(then, Instant.now())));
        }
        // More of the same later does not put it off.
        m.on(quote(100, "10.01", 40, "10.03", 40));
        assertTrue(m.settledSince(then));
        assertFalse(m.settledSince(now), "it is drawn already");
    }

    @Test
    void withoutTheTradeFeedSchwabsDepthIsWhole() {
        schwab(0, "10.02", "10.03", "10.02");
        m.on(quote(0, "10.02", 40, "10.03", 40));
        booksOf(0);
        m.on(quote(100, "10.00", 30, "10.01", 30));
        m.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "gone"));
        draw();
        bids(350, 200, 0);
        asks(0, 100, 70, 500);
    }

    /** Whether the depth counts as stopped this long from now. */
    private boolean lateIn(long millis) {
        return m.isDepthLate(System.nanoTime() + millis * 1_000_000);
    }

    @Test
    void depthIsLateWhenThePriceMovedAndSchwabSaysNothing() {
        schwab(0, "10.00", "10.02", "10.01");
        m.on(quote(100, "10.00", 40, "10.02", 40));
        assertFalse(lateIn(60_000), "nothing moved, so silence is fine");
        m.on(quote(300, "10.03", 40, "10.05", 40));
        assertFalse(lateIn(2_000), "Schwab needs about a second");
        assertTrue(lateIn(3_100));
        m.on(quote(900, "10.04", 40, "10.06", 40));
        assertTrue(lateIn(3_100), "more moves do not give it more time");
        schwab(950, "10.04", "10.06", "10.05");
        assertFalse(lateIn(60_000));
    }

    @Test
    void anythingFromSchwabGivesItTimeAgain() throws Exception {
        schwab(0, "10.00", "10.02", "10.01");
        m.on(quote(300, "10.03", 40, "10.05", 40));
        long moved = System.nanoTime();
        Thread.sleep(50);
        m.onBook(new Book("NYSE_BOOK", "X", List.of(), List.of(), T, Arrival.now()));
        assertFalse(m.isDepthLate(moved + PriceTrail.KEPT + 10_000_000));
        assertTrue(lateIn(3_100));
    }

    @Test
    void depthIsNotLateWithoutALiveQuoteToCompare() {
        schwab(0, "10.00", "10.02", "10.01");
        m.on(quote(300, "10.03", 40, "10.05", 40));
        m.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "", Instant.now()));
        assertFalse(lateIn(60_000));
        m.on(quote(400, "0", 0, "10.02", 40));
        assertFalse(lateIn(60_000), "one side is empty and the other the same");
    }
}
