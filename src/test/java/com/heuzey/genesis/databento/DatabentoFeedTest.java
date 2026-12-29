package com.heuzey.genesis.databento;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.Halt.Mark;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.Wait;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class DatabentoFeedTest {

    private static final int REGULAR = 1;
    private static final int ODD_LOT = 12;
    private static final int CLOSED = 2;
    /** All that was asked for from the past has come. */
    private static final byte[] CAUGHT_UP = Dbn.all(Dbn.system(3), Dbn.system(3), Dbn.system(3), Dbn.system(3));

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<FeedEvent> events = new CopyOnWriteArrayList<>();
    private final MarketState market = new MarketState(true);
    private final Instant now = Instant.now();
    private FakeDatabento server;
    private DatabentoFeed feed;

    @BeforeEach
    void start() throws Exception {
        server = new FakeDatabento();
        secrets.write(DatabentoStream.KEY, FakeDatabento.KEY);
        feed = new DatabentoFeed(secrets, server.address(), Duration.ofMillis(50));
    }

    @AfterEach
    void stop() throws Exception {
        feed.close();
        server.close();
    }

    private FakeDatabento.Connection live(String symbol) throws Exception {
        int before = server.connections.size();
        long live = states(Status.LIVE);
        feed.subscribe(symbol, e -> {
            events.add(e);
            market.on(e);
        });
        // Not before the server has begun with the data.
        Wait.until("live", () -> states(Status.LIVE) > live && server.connections.size() > before && server.connections.get(before).started);
        return server.connections.get(before);
    }

    private long states(Status status) {
        return all(FeedEvent.State.class).stream().filter(s -> s.status() == status).count();
    }

    private <E extends FeedEvent> List<E> all(Class<E> kind) {
        return events.stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    /** The bids and asks of the exchanges, by name. */
    private Map<String, String> depth() {
        Map<String, String> all = new TreeMap<>();
        for (Book b : market.books()) {
            all.put(b.source(), side(b.bids()) + " / " + side(b.asks()));
        }
        return all;
    }

    private static String side(List<Level> levels) {
        return levels.isEmpty() ? "-" : levels.getFirst().size() + " at " + Px.format(levels.getFirst().price());
    }

    /** The example in Databento's own description of the login. */
    @Test
    void answersThePuzzleWithoutSendingTheKey() throws Exception {
        assertEquals("6d3c875bb9f8cf503c3ed83ee5f476a3ad53f0c67706c51cf42d2db5ad8ff5a9-mNUM6", DatabentoStream.answer(FakeDatabento.PUZZLE, FakeDatabento.KEY));
        live("SPY");
        assertTrue(server.logins.getFirst().startsWith("auth=6d3c875bb9f8cf503c3ed83ee5f476a3ad53f0c67706c51cf42d2db5ad8ff5a9-mNUM6|dataset=EQUS.SIP|"));
        assertFalse(server.logins.getFirst().contains(FakeDatabento.KEY));
    }

    @Test
    void asksForWhatIsLiveAndForWhatWasBefore() throws Exception {
        List<String> r = live("BRK/B").requests;
        assertEquals(8, r.size());
        assertEquals("schema=trades|stype_in=raw_symbol|symbols=BRK.B", r.get(0));
        assertTrue(r.get(2).startsWith("schema=mbp-1|") && !r.get(2).contains("start="));
        assertEquals("schema=bbo-1m|stype_in=raw_symbol|symbols=BRK.B|start=0", r.get(3));
        long start = Long.parseLong(r.get(4).substring(r.get(4).indexOf("start=") + 6)) / 1_000_000_000L;
        assertTrue(r.get(4).startsWith("schema=bbo-1s|") && Math.abs(Instant.now().getEpochSecond() - 90 - start) < 15);
        assertEquals("start_session=1", r.getLast());
    }

    @Test
    void readsTradesWithTheirConditions() throws Exception {
        FakeDatabento.Connection c = live("SPY");
        c.send(Dbn.trade(Dbn.NASDAQ, now, "738.41", 100, REGULAR), Dbn.trade(131, now, "738.41505", 40, REGULAR, 0, 0, ODD_LOT),
                // Less than one share.
                Dbn.trade(131, now, "738.42", 0, REGULAR, 0, 0, ODD_LOT), Dbn.trade(Dbn.NYSE, now, "738.43", 300, REGULAR));
        Wait.until("the trades", () -> all(FeedEvent.Trade.class).size() == 3);
        List<FeedEvent.Trade> trades = all(FeedEvent.Trade.class);
        assertEquals(new BigDecimal("738.4100"), trades.get(0).price());
        assertEquals(new BigDecimal("100"), trades.get(0).size());
        assertEquals("XNAS", trades.get(0).exchange());
        assertEquals("SPY", trades.get(0).symbol());
        assertEquals(now, trades.get(0).time());
        assertTrue(trades.get(0).setsLast());
        assertEquals(new BigDecimal("738.41505"), trades.get(1).price());
        assertFalse(trades.get(1).setsLast());
        assertEquals("XNYS", trades.get(2).exchange());
    }

    @Test
    void someConditionsKeepTheLastPriceAsItIs() {
        assertTrue(Conditions.setsLast(REGULAR | 9 << 8));
        // Extended hours, average price, official opening price, sold last.
        for (int other : List.of(22, 3, 19, 14)) {
            assertFalse(Conditions.setsLast(REGULAR | other << 16), "" + other);
        }
        assertTrue(Conditions.isNew(REGULAR | ODD_LOT << 24));
        assertFalse(Conditions.isNew(REGULAR | 27 << 8));
    }

    @Test
    void theDepthIsTheQuoteOfEachExchange() throws Exception {
        FakeDatabento.Connection c = live("SPY");
        c.send(CAUGHT_UP, Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.NYSE, now, "10.01", 300, "10.03", 200, REGULAR),
                Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.ARCA, now, "10.02", 100, "10.04", 500, REGULAR));
        Wait.until("both", () -> depth().size() == 2);
        assertEquals("{ARCX=100 at 10.02 / 500 at 10.04, XNYS=300 at 10.01 / 200 at 10.03}", depth().toString());
        c.send(Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.NYSE, now.plusMillis(1), "10.02", 700, null, 0, REGULAR));
        Wait.until("the new quote", () -> depth().get("XNYS").equals("700 at 10.02 / -"));
        // A trade among the quotes has the quote from before it.
        byte[] trade = Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.NYSE, now.plusMillis(1), "9.00", 700, null, 0, REGULAR);
        trade[28] = 'T';
        c.send(trade, Dbn.trade(Dbn.NYSE, now, "10.02", 100, REGULAR));
        Wait.until("the trade", () -> all(FeedEvent.Trade.class).size() == 1);
        assertEquals("700 at 10.02 / -", depth().get("XNYS"));
        // A quote that nobody can trade with, and one that is gone.
        c.send(Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.NYSE, now.plusMillis(2), "10.02", 700, "10.03", 100, CLOSED),
                Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.ARCA, now.plusMillis(2), null, 0, null, 0, 0));
        Wait.until("none", () -> depth().isEmpty());
    }

    @Test
    void replayedQuotesAreOnlyShownOnceAllOfThemAreThere() throws Exception {
        // From before the exchanges began their day, long ago, a minute ago, and after that but reported earlier.
        server.first = Dbn.all(server.first, Dbn.quote(DbnRecord.VENUE_MINUTE, Dbn.NASDAQ, now.minus(Duration.ofHours(25)), "9.00", 100, "9.10", 100, REGULAR),
                Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.ARCA, now, "10.02", 100, "10.04", 500, REGULAR),
                Dbn.quote(DbnRecord.VENUE_MINUTE, Dbn.ARCA, now.minusSeconds(30), "9.90", 100, "9.95", 100, REGULAR),
                Dbn.quote(DbnRecord.VENUE_MINUTE, Dbn.NYSE, now.minusSeconds(60), "9.99", 100, "10.05", 100, REGULAR));
        FakeDatabento.Connection c = live("SPY");
        c.send(Dbn.trade(Dbn.NYSE, now, "10.03", 100, REGULAR));
        Wait.until("the trade", () -> !all(FeedEvent.Trade.class).isEmpty());
        assertTrue(all(FeedEvent.VenueQuote.class).isEmpty(), "old quotes look like live ones");
        c.send(CAUGHT_UP);
        Wait.until("the depth", () -> depth().size() == 2);
        assertEquals("{ARCX=100 at 10.02 / 500 at 10.04, XNYS=100 at 9.99 / 100 at 10.05}", depth().toString());
    }

    @Test
    void liveDepthCountsInsteadOfSchwabsUntilItIsLost() throws Exception {
        market.onBook(new Book("NYSE_BOOK", "SPY", List.of(new Level(px("9.98"), 900)), List.of(), Arrival.now()));
        assertEquals("{NYSE_BOOK=900 at 9.98 / -}", depth().toString());
        FakeDatabento.Connection c = live("SPY");
        c.send(CAUGHT_UP, Dbn.quote(DbnRecord.VENUE_QUOTE, Dbn.NYSE, now, "10.01", 300, "10.03", 200, REGULAR));
        Wait.until("the live depth", () -> depth().containsKey("XNYS"));
        assertEquals(1, depth().size());
        server.answer = "success=0|error=try later";
        c.drop();
        Wait.until("Schwab's", () -> depth().containsKey("NYSE_BOOK"));
    }

    @Test
    void theQuoteOfTheMarketIsTheBidAndAsk() throws Exception {
        market.onTop(new Top("SPY", px("10.00"), px("10.05"), px("10.02"), 5_000, now.minusSeconds(1), now.minusSeconds(1), Arrival.now()));
        live("SPY").send(Dbn.quote(DbnRecord.MARKET_QUOTE, Dbn.MARKET, now, "10.02", 400, "10.03", 200, 0), Dbn.trade(Dbn.NYSE, now, "10.03", 100, REGULAR));
        Wait.until("the quote", () -> market.top().bid() == px("10.02") && market.top().last() == px("10.03"));
        assertEquals(px("10.03"), market.top().ask());
        assertEquals(400, market.live().bidSize());
    }

    // Halts

    private byte[] limits(Instant at, String up, String down) {
        return Dbn.all(Dbn.statistic(at, 17, up), Dbn.statistic(at, 18, down));
    }

    private byte[] collar(Instant at, String reference, String high, String low) {
        return Dbn.all(Dbn.statistic(at, 24, reference), Dbn.statistic(at, 25, high), Dbn.statistic(at, 26, low));
    }

    private void range(String low, String high) {
        assertEquals(low + " to " + high, Px.format(market.halt().price(Mark.REOPEN_LOW)) + " to " + Px.format(market.halt().price(Mark.REOPEN_HIGH)));
    }

    @Test
    void theExchangesOwnRangeForTheReopening() throws Exception {
        FakeDatabento.Connection c = live("SPY");
        c.send(CAUGHT_UP, limits(now, "5.50", "4.50"), Dbn.status(Dbn.MARKET, now.plusSeconds(1), 9, 50), collar(now.plusSeconds(1), "5.50", "5.78", "4.50"));
        Wait.until("the range", () -> market.halt() != null && market.halt().exact());
        range("4.50", "5.78");
        assertEquals("Volatility pause", market.halt().reason());
        assertEquals(now.plusSeconds(301), market.halt().earliest());
        // Extended, with a wider range that is just as certain.
        c.send(collar(now.plusSeconds(301), "5.50", "6.06", "4.50"));
        Wait.until("the extension", () -> market.halt().extensions() == 1);
        range("4.50", "6.06");
        assertTrue(market.halt().exact());
        // A trade of one exchange that was reported late does not end it, and an exchange that stops alone is no halt.
        c.send(Dbn.trade(Dbn.NYSE, now.plusSeconds(400), "5.60", 100, 27), Dbn.status(Dbn.MARKET, now.plusSeconds(601), 7, 0));
        Wait.until("trading", () -> !market.halt().isOn());
        c.send(Dbn.status(Dbn.NYSE, now.plusSeconds(700), 8, 60), Dbn.trade(Dbn.ARCA, now.plusSeconds(701), "5.61", 100, REGULAR));
        Wait.until("the last trade", () -> all(FeedEvent.Trade.class).size() == 2);
        assertFalse(market.halt().isOn());
    }

    @Test
    void aHaltFromBeforeIsPutTogetherInTheRightOrder() throws Exception {
        // First all changes of the trading status, and then all prices.
        server.first = Dbn.all(server.first, Dbn.status(Dbn.MARKET, now.minusSeconds(3000), 9, 50), Dbn.status(Dbn.MARKET, now.minusSeconds(2700), 7, 0),
                Dbn.status(Dbn.MARKET, now.minusSeconds(60), 8, 30), limits(now.minusSeconds(5000), "5.50", "4.50"),
                collar(now.minusSeconds(3000), "5.50", "5.78", "4.50"), limits(now.minusSeconds(2000), "6.00", "5.00"));
        FakeDatabento.Connection c = live("SPY");
        assertNull(market.halt());
        c.send(CAUGHT_UP);
        Wait.until("the halt", () -> market.halt() != null);
        Halt h = market.halt();
        assertEquals("News pending", h.reason());
        assertEquals(now.minusSeconds(60), h.since());
        assertTrue(h.isOn());
        assertEquals(List.of(), h.levels(), "the range was for an earlier pause");
        assertEquals(1, all(FeedEvent.HaltChange.class).size(), "only what counts now");
    }

    // The connection

    @Test
    void eachSymbolHasItsOwnConnectionWhichEndsWithIt() throws Exception {
        FakeDatabento.Connection spy = live("SPY");
        List<FeedEvent> second = new CopyOnWriteArrayList<>();
        feed.subscribe("SPY", second::add);
        assertEquals(Status.LIVE, assertInstanceOf(FeedEvent.State.class, second.getFirst()).status());
        FakeDatabento.Connection aapl = live("AAPL");
        aapl.send(Dbn.trade(Dbn.NASDAQ, now, "344.56", 100, REGULAR));
        Wait.until("the trade", () -> all(FeedEvent.Trade.class).size() == 1);
        assertEquals("AAPL", all(FeedEvent.Trade.class).getFirst().symbol());
        assertEquals(2, server.connections.size());
        feed.close();
        Wait.until("both ends", () -> spy.isGone() && aapl.isGone());
    }

    @Test
    void reconnectsWhenTheConnectionBreaks() throws Exception {
        live("SPY").drop();
        Wait.until("the second", () -> server.connections.size() == 2 && server.connections.get(1).started && states(Status.LIVE) == 2);
        assertEquals(1, states(Status.RECONNECTING));
        server.connections.get(1).send(Dbn.trade(Dbn.NYSE, now, "10.03", 100, REGULAR));
        Wait.until("a trade", () -> all(FeedEvent.Trade.class).size() == 1);
    }

    private FeedEvent.State failure(String symbol) throws InterruptedException {
        feed.subscribe(symbol, events::add);
        Wait.until("the failure", () -> feed.connection() != null && feed.connection().status() != Status.CONNECTING && feed.connection().status() != Status.LIVE
                || all(FeedEvent.State.class).stream().anyMatch(s -> s.status() == Status.FAILED));
        return all(FeedEvent.State.class).getLast();
    }

    @Test
    void aWrongKeyIsNotTriedAgain() throws Exception {
        server.answer = "success=0|error=Authentication failed.";
        FeedEvent.State s = failure("SPY");
        assertEquals(Status.FAILED, s.status());
        assertEquals("Databento login failed: Authentication failed.", s.detail());
        Thread.sleep(200);
        assertEquals(1, server.logins.size());
    }

    @Test
    void tooManyConnectionsAreTriedAgain() throws Exception {
        server.answer = "success=0|error=User has reached their open connection limit";
        assertEquals(Status.RECONNECTING, failure("SPY").status());
        server.answer = "success=1";
        Wait.until("the next try", () -> feed.connection().status() == Status.LIVE);
    }

    @Test
    void anUnknownSymbolSaysSo() throws Exception {
        server.first = Dbn.error(4, "Failed to resolve symbol QQQQQ");
        FeedEvent.State s = failure("QQQQQ");
        assertEquals(Status.FAILED, s.status());
        assertEquals("Databento: Failed to resolve symbol QQQQQ", s.detail());
        Thread.sleep(300);
        assertEquals(1, server.logins.size(), "asking again cannot help");
        assertEquals(Status.FAILED, feed.connection().status());
    }

    @Test
    void withoutAKeyNothingIsSent() throws Exception {
        secrets.delete(DatabentoStream.KEY);
        assertEquals("No Databento key stored", failure("SPY").detail());
        assertTrue(server.logins.isEmpty());
    }

    @Test
    void aNewKeyIsTriedWithoutASymbol() throws Exception {
        server.answer = "success=0|error=Authentication failed.";
        feed.connect();
        Wait.until("the refusal", () -> feed.connection() != null);
        assertEquals(Status.FAILED, feed.connection().status());
        server.answer = "success=1";
        feed.connect();
        Wait.until("the login", () -> feed.connection() == null);
    }

    @Test
    void aBurstLosesNothing() throws Exception {
        FakeDatabento.Connection c = live("SPY");
        for (int i = 0; i < 50; i++) {
            byte[][] batch = new byte[400][];
            for (int j = 0; j < batch.length; j++) {
                batch[j] = Dbn.trade(Dbn.NYSE, now, "10.03", i * 400 + j + 1, REGULAR);
            }
            c.send(batch);
        }
        Wait.until("20,000 trades", () -> events.size() >= 20_000 && all(FeedEvent.Trade.class).size() == 20_000);
        assertEquals(new BigDecimal(20_000), all(FeedEvent.Trade.class).getLast().size());
    }
}
