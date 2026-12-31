package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.orders.OrderRequest.Type;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** The simulated broker with the same two feeds as the ladder: Schwab's slow quotes and the live ones. It fills 100 shares per quote. */
class SimulatedFillsTest {

    private static final Instant T = Instant.parse("2026-01-05T15:00:00Z");

    private final TestClock time = new TestClock();
    private final List<TradeListener> live = new CopyOnWriteArrayList<>();
    private final MarketState window = new MarketState();
    private DepthListener schwab;
    private SimulatedGateway broker;
    private DepthFeed watched;

    /** Opens a window on the stock, where Schwab's quote is 10.00 to 10.02. */
    private void open(FeedInfo info) {
        time.now = T;
        broker = new SimulatedGateway(new SessionClock(time, TradingDay::standard), Duration.ZERO, 100);
        watched = broker.watching(new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                schwab = listener;
            }

            @Override
            public void unsubscribe(DepthListener listener) {
            }

            @Override
            public void close() {
            }
        }, new TradeFeed() {
            @Override
            public void subscribe(String symbol, TradeListener listener) {
                live.add(listener);
            }

            @Override
            public void unsubscribe(TradeListener listener) {
                live.remove(listener);
            }

            @Override
            public FeedInfo info() {
                return info;
            }

            @Override
            public void close() {
            }
        });
        watched.subscribe("X", window);
        schwab(0, "10.00", "10.02", "10.01");
    }

    @AfterEach
    void stop() {
        broker.close();
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private void schwab(int millis, String bid, String ask, String last) {
        schwab.onTop(new Top("X", px(bid), px(ask), px(last), 0, T.plusMillis(millis), T.plusMillis(millis), Arrival.now()));
    }

    private void quote(int millis, String bid, String ask) {
        live.forEach(l -> l.on(new FeedEvent.Quote("X", new BigDecimal(bid), new BigDecimal(ask), 40, 40, T.plusMillis(millis), Arrival.now())));
    }

    private void trade(int millis, String price) {
        live.forEach(l -> l.on(new FeedEvent.Trade("X", millis, "Q", new BigDecimal(price), BigDecimal.TEN, T.plusMillis(millis), Arrival.now(), true)));
    }

    private void place(Type type, String price, long shares) {
        assertInstanceOf(OrderGateway.Accepted.class, broker.place(new OrderRequest("X", Instruction.BUY, type, px(price), shares, Hours.REG)));
    }

    private void holds(long shares, String average) {
        var position = broker.read("X").position();
        assertEquals(shares, position.shares().longValue());
        assertEquals(0, new BigDecimal(average).compareTo(position.averagePrice()), position.averagePrice().toString());
    }

    @Test
    void ordersFillAtTheLiveQuoteAndNotAtSchwabsOldOne() {
        open(FeedInfo.SIP);
        place(Type.LIMIT, "9.95", 100);
        assertEquals(1, live.size(), "live quotes come once there is an order");
        quote(100, "9.97", "9.99");
        holds(0, "0");
        quote(200, "9.93", "9.94");
        holds(100, "9.94");
    }

    @Test
    void anOlderLiveQuoteDoesNotCount() {
        open(FeedInfo.SIP);
        place(Type.LIMIT, "9.95", 100);
        quote(-100, "9.90", "9.91");
        holds(0, "0");
    }

    @Test
    void noQuoteFillsTwice() {
        open(FeedInfo.SIP);
        place(Type.LIMIT, "9.95", 500);
        quote(1_000, "9.93", "9.94");
        holds(100, "9.94");
        trade(1_010, "9.94");
        // Older than the live quote, which therefore still counts.
        schwab(500, "9.99", "10.01", "10.00");
        holds(100, "9.94");
        // The live quotes stop, and Schwab's last one was from before all of this.
        live.forEach(l -> l.on(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "")));
        holds(100, "9.94");
        schwab(2_000, "9.91", "9.92", "9.92");
        holds(200, "9.93");
    }

    @Test
    void aStopStartsAtALiveTrade() {
        open(FeedInfo.SIP);
        place(Type.STOP, "10.05", 100);
        quote(100, "10.04", "10.06");
        holds(0, "0");
        trade(110, "10.05");
        holds(100, "10.06");
    }

    @Test
    void theQuotesOfOneExchangeAreNotUsed() {
        open(FeedInfo.IEX);
        place(Type.LIMIT, "9.95", 100);
        assertEquals(0, live.size());
        schwab(100, "9.93", "9.94", "9.94");
        holds(100, "9.94");
    }

    @Test
    void liveQuotesEndSomeTimeAfterTheLastOrder() {
        open(FeedInfo.SIP);
        broker.followOrders(System.nanoTime());
        assertEquals(0, live.size(), "no order, so nothing to follow");
        place(Type.LIMIT, "9.95", 100);
        long later = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        broker.followOrders(later);
        assertEquals(1, live.size(), "the order still works");
        quote(200, "9.93", "9.94");
        broker.followOrders(System.nanoTime());
        assertEquals(1, live.size());
        broker.followOrders(later);
        assertEquals(0, live.size());
        place(Type.LIMIT, "9.90", 100);
        assertEquals(1, live.size());
        watched.unsubscribe(window);
        assertEquals(0, live.size(), "no window shows it any more");
    }

    @Test
    void aWindowThatOpensLaterBringsTheLiveQuotesBack() {
        open(FeedInfo.SIP);
        place(Type.LIMIT, "9.95", 100);
        watched.unsubscribe(window);
        broker.followOrders(System.nanoTime());
        assertEquals(0, live.size());
        watched.subscribe("X", window);
        schwab(300, "10.00", "10.02", "10.01");
        broker.followOrders(System.nanoTime());
        assertEquals(1, live.size());
    }
}
