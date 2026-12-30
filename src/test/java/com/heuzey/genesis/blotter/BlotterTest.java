package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Execution;
import com.heuzey.genesis.feed.AccountDay.Holding;
import com.heuzey.genesis.feed.AccountDay.Status;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class BlotterTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    private final Map<String, DepthListener> quotes = new ConcurrentHashMap<>();
    private volatile List<Bar> days = List.of();
    private AccountFeed.DayListener feed;
    private Blotter blotter;

    /** An interface of which only some calls matter here. */
    private static <T> T some(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> answer.apply(m.getName(), args)));
    }

    @BeforeEach
    void start() {
        blotter = new Blotter(new Book("Test", false, some(AccountFeed.class, (name, args) -> {
            if (name.equals("followDay")) {
                feed = (AccountFeed.DayListener) args[0];
            }
            return null;
        }), null), some(DepthFeed.class, (name, args) -> {
            if (name.equals("subscribe")) {
                quotes.put((String) args[0], (DepthListener) args[1]);
            } else if (name.equals("unsubscribe")) {
                quotes.values().remove(args[0]);
            }
            return null;
        }), some(PriceHistory.class, (name, args) -> name.equals("days") ? days : null));
    }

    @AfterEach
    void stop() {
        blotter.close();
        assertTrue(quotes.isEmpty());
    }

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static Entry fill(String symbol, String instruction, String shares, String price) {
        return new Entry(symbol + instruction, symbol, instruction, "LMT", 0, false, n(shares), n(shares),
                List.of(new Execution(n(shares), n(price), DAY.atTime(10, 0).atZone(FeedInfo.MARKET).toInstant())), Status.FILLED, null, null, "");
    }

    private void read(Map<String, Holding> positions, Entry... orders) {
        feed.onDay(AccountDay.of(DAY, List.of(orders), positions, System.nanoTime()));
    }

    private static Bar day(LocalDate date, long close) {
        return Bar.of(date.atTime(9, 30).atZone(FeedInfo.MARKET).toEpochSecond(), close, close, close, close, 1);
    }

    private BigDecimal total(String symbol) {
        return blotter.results().stream().filter(r -> r.symbol().equals(symbol)).findFirst().orElseThrow().total();
    }

    @Test
    void openPositionsFollowTheMarket() {
        read(Map.of("AAA", new Holding(n("100"), n("10.10"), n("7")), "NEVER", new Holding(n("5"), n("1"), null)), fill("AAA", "BUY", "100", "10.00"),
                fill("BBB", "BUY", "10", "5"), fill("BBB", "SELL", "10", "6"));
        assertEquals(List.of("AAA", "BBB"), blotter.results().stream().map(DayResult::symbol).toList());
        assertEquals(0, n("10").compareTo(total("AAA")));
        assertEquals(0, n("10").compareTo(total("BBB")));
        assertEquals(n("7"), blotter.results().getFirst().byBroker());
        assertEquals(Set.of("AAA"), quotes.keySet());
        quotes.get("AAA").onTop(new DepthListener.Top("AAA", 0, 0, Px.of(n("10.50")), 0, Arrival.now()));
        assertEquals(0, n("50").compareTo(total("AAA")));
        read(Map.of(), fill("AAA", "BUY", "100", "10.00"), fill("AAA", "SELL", "100", "11.00"));
        assertEquals(0, n("100").compareTo(total("AAA")));
        assertTrue(quotes.isEmpty());
    }

    @Test
    void theCloseOfTheDayBeforeIsLoadedWhenNeeded() throws Exception {
        days = List.of(day(DAY.minusDays(2), 90_000), day(DAY.minusDays(1), 100_000), day(DAY, 120_000));
        read(Map.of("AAA", new Holding(n("50"), n("12"), null)), fill("AAA", "SELL", "50", "11.00"));
        until("the close", () -> total("AAA") != null);
        assertEquals(0, n("150").compareTo(total("AAA")));
    }

    @Test
    void anOldCloseDoesNotCount() throws Exception {
        days = List.of(day(DAY.minusDays(30), 90_000));
        read(Map.of("AAA", new Holding(n("50"), n("12"), null)), fill("AAA", "SELL", "50", "11.00"));
        assertNull(total("AAA"));
        Thread.sleep(100);
        assertNull(total("AAA"));
    }

    @Test
    void troubleKeepsWhatWasKnownAndAnOlderAnswerIsIgnored() {
        assertEquals("Loading", blotter.unknown());
        long now = System.nanoTime();
        AccountDay newer = AccountDay.of(DAY, List.of(), Map.of(), now);
        feed.onDay(newer);
        feed.onDay(AccountDay.of(DAY, List.of(fill("AAA", "BUY", "1", "1")), Map.of(), now - 1));
        assertSame(newer, blotter.day());
        assertNull(blotter.unknown());
        feed.onUnknown("no answer");
        assertSame(newer, blotter.day());
        assertEquals("no answer", blotter.unknown());
    }
}
