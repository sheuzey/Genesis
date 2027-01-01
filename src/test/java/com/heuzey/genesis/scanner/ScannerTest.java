package com.heuzey.genesis.scanner;

import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class ScannerTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 1, 5);

    private final TestClock clock = new TestClock();
    private final Map<String, Listing> listings = new HashMap<>();
    private final Map<String, Traded> traded = new HashMap<>();
    private final Map<String, Long> volumes = new HashMap<>();
    private final Map<String, Headline> news = new HashMap<>();
    private final Map<String, Long> floats = new HashMap<>();
    private final List<String> asked = new ArrayList<>();
    /** What the live trades were asked for, and who hears them. */
    private final List<Set<String>> watches = new ArrayList<>();
    private TradeListener live;
    private IOException failure;
    private IOException noListings;
    /** What happens while the prices are being read. */
    private Runnable meanwhile = () -> {
    };
    private IOException noFloats;
    private IOException noNews;
    private final Scanner scanner = new Scanner(new ScanSource() {
        @Override
        public Map<String, Listing> listings(LocalDate day) throws IOException {
            asked.add("listings " + day);
            if (noListings != null) {
                throw noListings;
            }
            return Map.copyOf(listings);
        }

        @Override
        public Map<String, Traded> traded(Collection<String> symbols, LocalDate day) throws IOException {
            if (failure != null) {
                throw failure;
            }
            asked.add("traded " + new TreeSet<>(symbols));
            meanwhile.run();
            Map<String, Traded> some = new HashMap<>(traded);
            some.keySet().retainAll(symbols);
            return some;
        }

        @Override
        public Map<String, Long> volumes(Collection<String> symbols, LocalDate day) {
            asked.add("volumes " + new TreeSet<>(symbols));
            return Map.copyOf(volumes);
        }

        @Override
        public Map<String, Headline> news(Collection<String> symbols, Instant since) throws IOException {
            asked.add("news " + new TreeSet<>(symbols) + " since " + since);
            if (noNews != null) {
                throw noNews;
            }
            return Map.copyOf(news);
        }
    }, () -> {
        if (noFloats != null) {
            throw noFloats;
        }
        return Map.copyOf(floats);
    }, new TradeFeed() {
        @Override
        public void subscribe(String symbol, TradeListener listener) {
        }

        @Override
        public void unsubscribe(TradeListener listener) {
        }

        @Override
        public void watch(Set<String> symbols, TradeListener listener) {
            watches.add(new TreeSet<>(symbols));
            live = listener;
        }

        @Override
        public FeedInfo info() {
            return FeedInfo.SIP;
        }

        @Override
        public void close() {
        }
    }, clock);

    @BeforeEach
    void start() {
        stock("UP", 2, 3, 6_000_000);
        stock("MORE", 2, 5, 20_000_000);
        stock("FLAT", 2, 2.02, 9_000_000);
        stock("QUIET", 2, 3, 400_000);
        stock("DEAR", 200, 300, 9_000_000);
    }

    private void stock(String symbol, double before, double now, long volume) {
        listings.put(symbol, new Listing(symbol, symbol + " Inc.", Px.of(BigDecimal.valueOf(before)), 1_000_000, null));
        traded.put(symbol, new Traded(Px.of(BigDecimal.valueOf(now)), volume, clock.now));
    }

    private List<String> symbols() {
        scanner.scan();
        assertEquals("", scanner.result().problem());
        return scanner.result().movers().stream().map(Mover::symbol).toList();
    }

    @Test
    void listsWhatMovedOnVolumeWithTheLargestChangeFirst() {
        assertEquals(List.of("MORE", "UP"), symbols());
        Mover first = scanner.result().movers().getFirst();
        assertEquals(150, first.change(), 0.001);
        assertEquals(20, first.relative(), 0.001);
        assertEquals(5, scanner.result().stocks());
        assertEquals(MONDAY, scanner.result().day());

        scanner.filter(new ScanFilter(0, 0, 10, 0, 0, false, 5, 2));
        assertEquals(List.of("MORE", "DEAR", "QUIET", "UP"), symbols());
        scanner.filter(new ScanFilter(0, 0, 0, 0, 0, false, 5, 2));
        assertEquals(5, symbols().size());
    }

    @Test
    void aStockWithoutAKnownFloatStays() {
        floats.put("UP", 20_000_001L);
        assertEquals(List.of("MORE"), symbols());
        assertNull(scanner.result().movers().getFirst().free());
        scanner.filter(new ScanFilter(0, 0, 10, 5, 20_000_001, false, 5, 2));
        assertEquals(List.of("MORE", "DEAR", "UP"), symbols());
        assertEquals(20_000_001L, scanner.result().movers().getLast().free());
    }

    @Test
    void aFloatFromBeforeTodaysSplitDoesNotCount() {
        floats.put("UP", 80_000_000L);
        listings.put("UP", new Listing("UP", "Up", 2 * Px.DOLLAR, 1_000_000, new Split(MONDAY, BigDecimal.ONE, BigDecimal.valueOf(40))));
        assertEquals(List.of("MORE", "UP"), symbols());
        assertNull(scanner.result().movers().getLast().free());
    }

    @Test
    void beforeTheOpeningItAsksForTheVolumeOfThoseThatMoved() {
        traded.replaceAll((s, t) -> new Traded(t.price(), Traded.UNKNOWN, t.at()));
        volumes.put("UP", 7_000_000L);
        assertEquals(List.of("UP"), symbols());
        assertEquals(7_000_000, scanner.result().movers().getFirst().traded().volume());
        assertTrue(asked.contains("volumes [MORE, QUIET, UP]"), asked.toString());
    }

    @Test
    void theListDoesWithoutFloatsAndNewsIfItMust() {
        noFloats = new IOException("no key");
        noNews = new IOException("too many");
        assertEquals(List.of("MORE", "UP"), symbols());
        assertEquals("No floats: no key. No news: too many", scanner.result().missing());
        noFloats = null;
        noNews = null;
        floats.put("UP", 5L);
        symbols();
        assertEquals("No floats: no key. No news: too many", scanner.result().missing(), "it does not ask again at once");
        clock.now = clock.now.plusSeconds(31);
        symbols();
        assertEquals("", scanner.result().missing());
        assertEquals(5L, scanner.result().movers().getLast().free());
    }

    @Test
    void newsCountsSinceTheLastClose() {
        Headline article = new Headline("1", clock.now, "Results", "Benzinga", "", List.of("UP"), null);
        news.put("UP", article);
        assertEquals(List.of("MORE", "UP"), symbols());
        // The Friday before, at 4 PM in New York.
        assertTrue(asked.contains("news [MORE, UP] since 2026-01-02T21:00:00Z"), asked.toString());
        assertEquals(article, scanner.result().movers().getLast().news());
        scanner.filter(new ScanFilter(0, 0, 10, 5, 0, true, 5, 2));
        assertEquals(List.of("UP"), symbols());
    }

    @Test
    void tellsWhenAStockCameIntoTheList() {
        symbols();
        assertEquals(List.of(Instant.MIN, Instant.MIN), scanner.result().movers().stream().map(Mover::since).toList());
        clock.now = clock.now.plusSeconds(3);
        stock("FLAT", 2, 9, 9_000_000);
        assertEquals(List.of("FLAT", "MORE", "UP"), symbols());
        assertEquals(clock.now, scanner.result().movers().getFirst().since());
        Instant then = clock.now;
        clock.now = clock.now.plusSeconds(3);
        symbols();
        assertEquals(then, scanner.result().movers().getFirst().since());
        scanner.filter(new ScanFilter(0, 0, 10, 0, 0, false, 5, 2));
        symbols();
        assertEquals(Instant.MIN, scanner.result().movers().stream().filter(m -> m.symbol().equals("QUIET")).findFirst().orElseThrow().since(), "the user asked for it");
    }

    @Test
    void aFailureKeepsTheOldList() {
        symbols();
        failure = new IOException("no connection");
        scanner.scan();
        assertEquals("no connection", scanner.result().problem());
        assertEquals(2, scanner.result().movers().size());
        failure = null;
        assertEquals(2, symbols().size());
        assertEquals(1, asked.stream().filter(a -> a.startsWith("listings")).count());
    }

    @Test
    void aDayBeginsAtFourInTheMorning() {
        assertEquals(MONDAY, Scanner.day(Instant.parse("2026-01-05T09:00:00Z")));
        assertEquals(LocalDate.of(2026, 1, 2), Scanner.day(Instant.parse("2026-01-05T08:59:59Z")), "the Friday before");
        assertEquals(LocalDate.of(2026, 12, 31), Scanner.day(Instant.parse("2027-01-01T15:00:00Z")), "a holiday");
        symbols();
        clock.now = Instant.parse("2026-01-06T09:00:01Z");
        symbols();
        assertEquals(List.of("listings 2026-01-05", "listings 2026-01-06"), asked.stream().filter(a -> a.startsWith("listings")).toList());
    }

    @Test
    void onlyLooksWhileItIsOpen() throws Exception {
        assertNull(scanner.result().at());
        scanner.open();
        until("the first list", () -> scanner.result().at() != null);
        assertTrue(scanner.hasTradedSince("UP", clock.now.minusSeconds(1)));
        assertFalse(scanner.hasTradedSince("UP", clock.now));
        assertFalse(scanner.hasTradedSince("NONE", clock.now));
        assertEquals("UP Inc.", scanner.name("UP"));
        assertEquals("", scanner.name("NONE"));
        scanner.close();
        assertFalse(scanner.isOpen());
    }

    /** Twelve trades in as many seconds, from one price to another. */
    private void rises(String symbol, double from, double to) {
        for (int i = 0; i < 12; i++) {
            clock.now = clock.now.plusSeconds(1);
            BigDecimal price = BigDecimal.valueOf(from + (to - from) * i / 11).setScale(4, RoundingMode.HALF_UP);
            live.on(new FeedEvent.Trade(symbol, i, "V", price, BigDecimal.valueOf(10_000), clock.now, Arrival.now()));
        }
    }

    @Test
    void hearsEveryTradeOfTheStocksAtTheUsersPrices() {
        stock("EDGE", 22, 23, 9_000_000);
        // It has not traded yet today.
        stock("ASLEEP", 4, 4, 0);
        traded.remove("ASLEEP");
        scanner.scan();
        assertEquals(List.of(Set.of("ASLEEP", "EDGE", "FLAT", "MORE", "QUIET", "UP")), watches);
        assertEquals(0, scanner.listensTo());
        live.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
        assertEquals(6, scanner.listensTo());
        scanner.scan();
        assertEquals(1, watches.size(), "nothing new to ask for");
        scanner.filter(new ScanFilter(0, 2 * Px.DOLLAR, 10, 5, 0, false, 5, 2));
        scanner.scan();
        assertEquals(Set.of("FLAT"), watches.getLast());
        scanner.filter(new ScanFilter(0, 2 * Px.DOLLAR, 10, 5, 0, false, 0, 2));
        scanner.scan();
        assertEquals(Set.of(), watches.getLast(), "the user does not look for runs");
    }

    @Test
    void aStockThatRunsIsThereAtOnce() {
        int[] rang = {0};
        scanner.onRun(() -> rang[0]++);
        floats.putAll(Map.of("FLAT", 5_000_000L, "QUIET", 90_000_000L));
        scanner.scan();
        rises("FLAT", 2.02, 2.03);
        assertEquals(List.of(), scanner.runners());
        rises("FLAT", 2.03, 2.30);
        rises("QUIET", 3, 4);
        assertEquals(1, rang[0], "the float of the other one is too large");
        Runner r = scanner.runners().getFirst();
        assertEquals("FLAT", r.symbol());
        assertEquals(1, scanner.runners().size());
        assertTrue(r.run().isOn());
        assertEquals(15, r.change(), 2);
        assertEquals(5_000_000L, r.free());
        assertNull(r.news());
        news.put("FLAT", new Headline("1", clock.now, "Results", "Benzinga", "", List.of("FLAT"), null));
        scanner.scan();
        assertEquals("Results", scanner.runners().getFirst().news().title());
        assertEquals(List.of("MORE", "UP"), symbols(), "it is no mover of the day yet");
    }

    @Test
    void afterABreakItGoesOnFromThePricesOfNow() {
        int[] rang = {0};
        scanner.onRun(() -> rang[0]++);
        scanner.scan();
        live.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
        rises("FLAT", 2.02, 2.03);
        live.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "Connecting"));
        clock.now = clock.now.plusSeconds(600);
        // These prices are from before the trades come again, so more can happen until then.
        meanwhile = () -> live.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
        scanner.scan();
        meanwhile = () -> {
        };
        rises("FLAT", 2.30, 2.31);
        assertEquals(List.of(), scanner.runners());
        stock("FLAT", 2, 2.31, 9_000_000);
        scanner.scan();
        rises("FLAT", 2.31, 2.32);
        assertEquals(List.of(), scanner.runners(), "it rose slowly while nobody looked");
        assertEquals(0, rang[0]);
        rises("FLAT", 2.32, 2.60);
        assertEquals(1, rang[0]);
        assertEquals("FLAT", scanner.runners().getFirst().symbol());
        live.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "Connecting"));
        live.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
        scanner.scan();
        assertEquals(1, scanner.runners().size(), "those from before the break stay in the list");
    }

    @Test
    void withoutTheStocksItDoesNotAskAgainAtOnce() throws Exception {
        noListings = new IOException("no answer");
        scanner.scan();
        scanner.scan();
        assertEquals("no answer", scanner.result().problem(), "it still says why");
        assertEquals(List.of("listings 2026-01-05"), asked);
        clock.now = clock.now.plusSeconds(61);
        scanner.scan();
        assertEquals(2, asked.size());
        noListings = null;
        scanner.scan();
        assertEquals(2, asked.size());
        // The user has added a key.
        scanner.open();
        scanner.retry();
        until("the list", () -> scanner.result().at() != null);
        scanner.close();
        assertEquals("", scanner.result().problem());
    }

    @Test
    void aLateReportIsNoTradeOfNow() {
        scanner.scan();
        Instant before = clock.now;
        assertTrue(scanner.hasTradedSince("UP", before.minusSeconds(1)));
        clock.now = clock.now.plusSeconds(60);
        traded.put("UP", new Traded(3 * Px.DOLLAR, 6_000_000, null));
        scanner.scan();
        assertEquals("", scanner.result().problem());
        assertFalse(scanner.hasTradedSince("UP", before));
        assertTrue(scanner.hasTradedSince("UP", before.minusSeconds(1)), "the trade before it still counts");
    }

    @Test
    void hearsNothingMoreOnceItIsClosed() {
        scanner.scan();
        live.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "Connecting"));
        assertEquals("Connecting", scanner.silence());
        scanner.close();
        assertEquals(Set.of(), watches.getLast());
        scanner.scan();
        assertEquals(2, watches.size(), "a look that was still going on does not start it again");
        assertEquals("", scanner.silence());
    }
}
