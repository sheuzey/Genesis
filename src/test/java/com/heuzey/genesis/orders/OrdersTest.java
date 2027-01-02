package com.heuzey.genesis.orders;

import com.heuzey.genesis.blotter.Blotter;
import com.heuzey.genesis.blotter.Book;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.orders.OrderRequest.Type;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.heuzey.genesis.testing.Wait.until;
import static com.heuzey.genesis.testing.Wait.untilNotice;
import static org.junit.jupiter.api.Assertions.*;

/** Everything here runs against the simulated broker. The market is 99.99 bid, 100.01 ask, 100.00 last. */
class OrdersTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);
    private static final OrderManager.Timing FAST = new OrderManager.Timing(Duration.ofMillis(5), Duration.ofSeconds(3),
            Duration.ofMillis(400), Duration.ofSeconds(60), Duration.ofMillis(300));

    private final TestClock time = new TestClock();
    private final MarketState market = new MarketState();
    private volatile TradingDay day = TradingDay.standard(DAY);
    private DepthListener feed;
    private SimulatedGateway broker;
    private OrderDesk desk;
    private OrderManager orders;
    private long clicks = 1;

    @BeforeEach
    void start() throws Exception {
        at("10:00");
        SessionClock clock = new SessionClock(time, d -> day);
        broker = new SimulatedGateway(clock, Duration.ZERO, 100);
        desk = new OrderDesk(broker, broker, new OrderRules(), clock, OrderLog.NONE, FAST, null);
        orders = desk.manager();
        broker.watching(new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                feed = listener;
            }

            @Override
            public void unsubscribe(DepthListener listener) {
            }

            @Override
            public void close() {
            }
        }).subscribe("TEST", market);
        orders.load("TEST", market);
        feed.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        shorting(Borrow.EASY, false);
        quote("99.99", "100.01", "100.00");
        until("the account", () -> orders.account() != null);
    }

    @AfterEach
    void stop() {
        orders.close();
        desk.close();
        broker.close();
    }

    // Helpers

    private void at(String clock) {
        time.now = DAY.atTime(LocalTime.parse(clock)).atZone(FeedInfo.MARKET).toInstant();
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private void quote(String bid, String ask, String last) {
        feed.onTop(new Top("TEST", px(bid), px(ask), px(last), 0, Arrival.now()));
    }

    private void shorting(Borrow borrow, Boolean restricted) {
        feed.onShorting(new Shorting("TEST", borrow, null, restricted));
    }

    private Decision click(Side side, String price, long shares, Hours hours, boolean control) {
        return orders.decide(new Intent.Click(side, px(price), shares, hours, control));
    }

    private Decision click(Side side, String price, long shares) {
        return click(side, price, shares, Hours.REG, false);
    }

    private void send(Decision d) {
        assertNull(d.blocked());
        orders.submit(d, clicks += 1_000_000_000L);
    }

    private long held() {
        return orders.account().position().shares().longValue();
    }

    private boolean settled() {
        return orders.working().stream().noneMatch(o -> o.id().startsWith("new-"));
    }

    /** Works an order until it is listed, and returns it. */
    private Order rest(Decision d) throws InterruptedException {
        List<String> before = orders.working().stream().map(Order::id).toList();
        send(d);
        until("the order", () -> settled() && orders.working().stream().anyMatch(o -> !before.contains(o.id())));
        return orders.working().stream().filter(o -> !before.contains(o.id())).findFirst().orElseThrow();
    }

    /** Buys or shorts at market until the position is there. */
    private void hold(long shares) throws InterruptedException {
        long left = Math.abs(shares);
        send(orders.decide(new Intent.Market(shares > 0 ? Side.BUY : Side.SELL, left, Hours.REG)));
        fillUntil("the position", () -> held() == shares && orders.working().isEmpty());
    }

    private void fillUntil(String what, BooleanSupplier condition) throws InterruptedException {
        until(what, () -> {
            quote("99.99", "100.01", "100.00");
            return condition.getAsBoolean();
        });
    }

    // Clicks

    @Test
    void theFourClickTypes() {
        assertEquals(new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("99.95"), 100, Hours.REG), click(Side.BUY, "99.95", 100).request());
        assertEquals(new OrderRequest("TEST", Instruction.BUY, Type.STOP, px("100.05"), 100, Hours.REG), click(Side.BUY, "100.05", 100).request());
        assertEquals(new OrderRequest("TEST", Instruction.SELL_SHORT, Type.LIMIT, px("100.05"), 100, Hours.REG), click(Side.SELL, "100.05", 100).request());
        assertEquals(new OrderRequest("TEST", Instruction.SELL_SHORT, Type.STOP, px("99.95"), 100, Hours.REG), click(Side.SELL, "99.95", 100).request());
        assertEquals("BUY +100 LMT", click(Side.BUY, "100.00", 100).label());
        assertEquals("SHORT -100 LMT", click(Side.SELL, "100.00", 100).label());
        assertEquals("BUY +100 STP REG", click(Side.BUY, "100.05", 100, Hours.EXT, false).label());
    }

    @Test
    void controlMakesALimitThatFillsAtOnceOnEitherSide() throws Exception {
        Decision buy = click(Side.BUY, "100.05", 100, Hours.REG, true);
        assertEquals(new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("100.05"), 100, Hours.REG), buy.request());
        assertEquals("BUY +100 MKTBL LMT", buy.label());
        send(buy);
        fillUntil("the buy", () -> held() == 100);
        assertEquals(0, new BigDecimal("100.01").compareTo(orders.account().position().averagePrice()));

        Decision sell = click(Side.SELL, "99.95", 100, Hours.REG, true);
        assertEquals("SELL -100 MKTBL LMT", sell.label());
        assertEquals(Type.LIMIT, sell.request().type());
        until("the list", () -> orders.working().isEmpty());
        send(sell);
        fillUntil("the sale", () -> held() == 0);
    }

    @Test
    void nothingFillsWhileTheStockIsHalted() throws Exception {
        feed.onHalted(true);
        assertTrue(market.halt().isOn());
        rest(click(Side.BUY, "100.05", 100, Hours.REG, true));
        for (int i = 0; i < 5; i++) {
            quote("99.99", "100.01", "100.00");
            Thread.sleep(20);
        }
        assertEquals(1, orders.working().size());
        assertEquals(0, held());
        feed.onHalted(false);
        fillUntil("the buy", () -> held() == 100);
    }

    @Test
    void controlStillObeysTheOtherRules() {
        assertEquals("BUY +100 LMT", click(Side.BUY, "99.95", 100, Hours.REG, true).label());
        at("08:00");
        assertNull(click(Side.BUY, "100.05", 100, Hours.EXT, true).blocked());
        assertTrue(click(Side.BUY, "100.05", 100, Hours.REG, true).blocked().contains("EXT"));
        at("09:27");
        assertTrue(click(Side.BUY, "100.05", 100, Hours.EXT, true).blocked().contains("gap"));
    }

    @Test
    void nothingIsSentIfTheMarketMovedAfterTheOrderWasShown() throws Exception {
        Decision shown = click(Side.BUY, "100.05", 100);
        assertEquals(Type.STOP, shown.request().type());
        quote("100.09", "100.11", "100.10");
        send(shown);
        untilNotice(orders, "The market moved");
        assertTrue(orders.working().isEmpty());
        assertEquals(0, held());
    }

    @Test
    void everyClickIsAnOrderHoweverFast() throws Exception {
        Decision onLadder = click(Side.BUY, "99.95", 10);
        Decision joinBid = atQuote(Side.BUY, Intent.Quote.BID, "99.99", Hours.REG);
        for (int i = 0; i < 5; i++) {
            orders.submit(onLadder, 1_000_000_000L);
            orders.submit(joinBid, 1_000_000_000L);
        }
        until("ten orders", () -> settled() && orders.working().size() == 10);
        assertEquals(10, broker.read("TEST").orders().size());
    }

    private Decision atQuote(Side side, Intent.Quote quote, String price, Hours hours) {
        return atQuote(side, quote, price, 0, hours);
    }

    private Decision atQuote(Side side, Intent.Quote quote, String price, int cents, Hours hours) {
        return orders.decide(new Intent.AtQuote(side, quote, px(price), cents * Px.CENT, 100, hours));
    }

    private static String shown(Decision d) {
        return d.label() + " " + Px.format(d.request().price());
    }

    @Test
    void anOffsetGoesFurtherIntoTheMarket() throws Exception {
        assertEquals("BUY +100 LMT 100.00", shown(atQuote(Side.BUY, Intent.Quote.BID, "99.99", 1, Hours.REG)));
        assertEquals("BUY +100 MKTBL LMT 100.01", shown(atQuote(Side.BUY, Intent.Quote.BID, "99.99", 2, Hours.REG)));
        assertEquals("BUY +100 MKTBL LMT 100.06", shown(atQuote(Side.BUY, Intent.Quote.ASK, "100.01", 5, Hours.REG)));
        assertEquals("SHORT -100 MKTBL LMT 99.94", shown(atQuote(Side.SELL, Intent.Quote.BID, "99.99", 5, Hours.REG)));
        assertEquals("SHORT -100 LMT 100.00", shown(atQuote(Side.SELL, Intent.Quote.ASK, "100.01", 1, Hours.REG)));
        assertEquals("There is no ask right now", atQuote(Side.BUY, Intent.Quote.ASK, "0", 5, Hours.REG).blocked());
        // It fills at the market's price, not at the limit.
        send(atQuote(Side.BUY, Intent.Quote.ASK, "100.01", 5, Hours.REG));
        fillUntil("the buy", () -> held() == 100);
        assertEquals(0, new BigDecimal("100.01").compareTo(orders.account().position().averagePrice()));
    }

    @Test
    void anOffsetAlwaysGivesAPriceThatExists() {
        // Below a dollar there are smaller steps than above it.
        quote("0.9950", "0.9975", "0.9950");
        assertEquals("BUY +100 MKTBL LMT 1.00", shown(atQuote(Side.BUY, Intent.Quote.ASK, "0.9975", 1, Hours.REG)));
        assertEquals("SHORT -100 MKTBL LMT 0.985", shown(atQuote(Side.SELL, Intent.Quote.BID, "0.9950", 1, Hours.REG)));
        quote("0.0100", "0.0200", "0.0100");
        assertEquals("The offset is more than the price", atQuote(Side.SELL, Intent.Quote.BID, "0.0100", 1, Hours.REG).blocked());
    }

    @Test
    void theOtherRulesLookAtThePriceWithTheOffset() {
        at("08:00");
        assertNull(atQuote(Side.BUY, Intent.Quote.BID, "99.99", 1, Hours.REG).blocked());
        assertTrue(atQuote(Side.BUY, Intent.Quote.BID, "99.99", 2, Hours.REG).blocked().contains("EXT"));
        assertEquals("BUY +100 MKTBL LMT EXT 100.01", shown(atQuote(Side.BUY, Intent.Quote.BID, "99.99", 2, Hours.EXT)));
    }

    @Test
    void theQuoteButtonsSendLimitsAtTheBidAndAsk() throws Exception {
        assertEquals("BUY +100 LMT", atQuote(Side.BUY, Intent.Quote.BID, "99.99", Hours.REG).label());
        assertEquals("BUY +100 MKTBL LMT", atQuote(Side.BUY, Intent.Quote.ASK, "100.01", Hours.REG).label());
        assertEquals("SHORT -100 MKTBL LMT", atQuote(Side.SELL, Intent.Quote.BID, "99.99", Hours.REG).label());
        assertEquals("SHORT -100 LMT", atQuote(Side.SELL, Intent.Quote.ASK, "100.01", Hours.REG).label());
        assertEquals("There is no bid right now", atQuote(Side.BUY, Intent.Quote.BID, "0", Hours.REG).blocked());
        send(atQuote(Side.BUY, Intent.Quote.ASK, "100.01", Hours.REG));
        fillUntil("the buy", () -> held() == 100);
        send(atQuote(Side.SELL, Intent.Quote.BID, "99.99", Hours.REG));
        fillUntil("the sale", () -> held() == 0);
    }

    @Test
    void joiningIsALimitEvenWhenTheLastTradeIsOutsideTheQuote() {
        quote("100.03", "100.05", "100.00");
        assertEquals(Type.LIMIT, atQuote(Side.BUY, Intent.Quote.BID, "100.03", Hours.REG).request().type());
        quote("99.95", "99.97", "100.00");
        assertEquals(Type.LIMIT, atQuote(Side.SELL, Intent.Quote.ASK, "99.97", Hours.REG).request().type());
    }

    @Test
    void theQuoteButtonsFollowTheSession() {
        at("08:00");
        assertEquals("BUY +100 MKTBL LMT EXT", atQuote(Side.BUY, Intent.Quote.ASK, "100.01", Hours.EXT).label());
        assertTrue(atQuote(Side.BUY, Intent.Quote.ASK, "100.01", Hours.REG).blocked().contains("EXT"));
    }

    // Working orders

    @Test
    void draggingReplacesTheOrderUnderANewId() throws Exception {
        Order first = rest(click(Side.BUY, "99.95", 100));
        send(orders.decide(new Intent.Move(first.id(), px("99.90"))));
        until("the move", () -> settled() && orders.working().size() == 1 && orders.working().getFirst().price() == px("99.90"));
        assertNotEquals(first.id(), orders.working().getFirst().id());
    }

    @Test
    void draggingALimitThroughTheMarketFillsItWithoutControl() throws Exception {
        Order limit = rest(click(Side.BUY, "99.95", 100));
        Decision moved = orders.decide(new Intent.Move(limit.id(), px("100.05")));
        assertEquals("BUY +100 MKTBL LMT", moved.label());
        Order stop = rest(click(Side.BUY, "100.05", 100));
        assertTrue(orders.decide(new Intent.Move(stop.id(), px("99.90"))).blocked().contains("stop cannot"));
        send(moved);
        fillUntil("the fill", () -> held() == 100);
    }

    @Test
    void draggingASellLimitBelowTheBidFillsIt() throws Exception {
        hold(100);
        Order limit = rest(click(Side.SELL, "100.05", 100));
        Decision moved = orders.decide(new Intent.Move(limit.id(), px("99.95")));
        assertEquals("SELL -100 MKTBL LMT", moved.label());
        send(moved);
        fillUntil("the sale", () -> held() == 0 && orders.working().isEmpty());
    }

    @Test
    void draggingAWaitingLimitThroughTheMarketKeepsItWaiting() throws Exception {
        at("08:00");
        Order limit = rest(click(Side.BUY, "99.95", 100));
        Decision moved = orders.decide(new Intent.Move(limit.id(), px("100.05")));
        assertNull(moved.blocked());
        assertEquals("BUY +100 LMT WAITS FOR OPEN", moved.label());
    }

    @Test
    void partialFillsLeaveTheRestWorking() throws Exception {
        Order o = rest(click(Side.BUY, "99.95", 250));
        quote("99.93", "99.95", "99.94");
        until("the first part", () -> held() == 100);
        assertEquals(o.id(), orders.working().getFirst().id());
        assertEquals(new BigDecimal("150"), orders.working().getFirst().remaining());
        assertEquals(150, orders.decide(new Intent.Move(o.id(), px("99.90"))).request().shares());
        quote("99.93", "99.95", "99.94");
        quote("99.93", "99.95", "99.94");
        until("the rest", () -> held() == 250 && orders.working().isEmpty());
    }

    @Test
    void aStopFillsOnceItsPriceTrades() throws Exception {
        rest(click(Side.BUY, "100.05", 100));
        quote("100.03", "100.04", "100.04");
        assertEquals(1, orders.working().size());
        quote("100.05", "100.06", "100.05");
        until("the stop", () -> held() == 100);
        assertEquals(0, new BigDecimal("100.06").compareTo(orders.account().position().averagePrice()));
    }

    @Test
    void aRejectionShowsTheBrokersWords() throws Exception {
        broker.rejectNext("Your account has a hold");
        send(click(Side.BUY, "99.95", 100));
        untilNotice(orders, "Rejected: Your account has a hold");
        until("removal", () -> orders.working().isEmpty());
    }

    @Test
    void anUnansweredOrderIsFoundAndNeverSentAgain() throws Exception {
        broker.loseNext(true);
        send(click(Side.BUY, "99.95", 100));
        untilNotice(orders, "The order did arrive");
        until("the order", () -> orders.working().size() == 1 && settled());
        assertNull(click(Side.BUY, "99.90", 100).blocked());
        assertEquals(1, broker.read("TEST").orders().size());
    }

    @Test
    void anOrderThatCannotBeFoundBlocksTheSymbolUntilTheUserHasChecked() throws Exception {
        broker.loseNext(false);
        send(click(Side.BUY, "99.95", 100));
        untilNotice(orders, "No answer");
        assertTrue(click(Side.BUY, "99.90", 100).blocked().contains("accounted for"));
        orders.flatten();
        untilNotice(orders, "Cannot close yet");
        until("the question", orders::needsCheck);
        assertTrue(click(Side.BUY, "99.90", 100).blocked().contains("accounted for"));
        assertTrue(broker.read("TEST").orders().isEmpty());
        orders.confirmMissing();
        assertNull(click(Side.BUY, "99.90", 100).blocked());
        assertTrue(orders.working().isEmpty());
    }

    @Test
    void anOrderCanFillWhileItIsBeingCancelled() throws Exception {
        Order o = rest(click(Side.BUY, "99.95", 100));
        broker.beforeNextCancel(() -> quote("99.93", "99.95", "99.94"));
        orders.cancel(List.of(o));
        untilNotice(orders, "Not cancelled");
        until("the fill", () -> held() == 100 && orders.working().isEmpty());
    }

    @Test
    void cancelsOneSideOrEverything() throws Exception {
        hold(100);
        rest(click(Side.BUY, "99.90", 100));
        rest(click(Side.SELL, "100.10", 100));
        orders.cancelAll(Side.BUY);
        until("the buys to go", () -> orders.working().size() == 1);
        assertEquals(Side.SELL, orders.working().getFirst().side());
        orders.cancelAll(null);
        until("everything to go", () -> orders.working().isEmpty());
    }

    // Cancels that come before the broker has answered

    /** Counted down when the held order has left. */
    private CountDownLatch reached;

    /** Holds the next order at the broker's door. Counting down lets it in. */
    private CountDownLatch holdNextOrder() {
        CountDownLatch go = new CountDownLatch(1);
        reached = new CountDownLatch(1);
        broker.beforeNextOrder(() -> {
            reached.countDown();
            await(go);
        });
        return go;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void nothingWorks() throws Exception {
        until("everything to go", () -> orders.working().isEmpty());
        assertTrue(broker.read("TEST").orders().isEmpty());
    }

    @Test
    void anOrderOnItsWayIsCancelledOnceItArrives() throws Exception {
        CountDownLatch go = holdNextOrder();
        send(click(Side.BUY, "99.90", 100));
        await(reached);
        orders.cancelAll(null);
        untilNotice(orders, "Cancelling as soon as the broker has the order");
        go.countDown();
        untilNotice(orders, "Cancel accepted");
        nothingWorks();
    }

    @Test
    void anOrderStillInTheQueueIsNeverSent() throws Exception {
        CountDownLatch go = holdNextOrder();
        send(click(Side.BUY, "99.90", 100));
        send(click(Side.BUY, "99.80", 100));
        await(reached);
        orders.cancelAll(Side.BUY);
        go.countDown();
        nothingWorks();
        // The broker numbers its orders, so the second one never got there.
        assertEquals("SIM-2", rest(click(Side.BUY, "99.90", 100)).id());
    }

    @Test
    void cancellingOneSideLeavesTheOtherOnItsWay() throws Exception {
        hold(100);
        CountDownLatch go = holdNextOrder();
        send(click(Side.SELL, "100.10", 100));
        await(reached);
        orders.cancelAll(Side.BUY);
        go.countDown();
        until("the sell", () -> orders.working().size() == 1 && settled());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aDraggedOrderIsCancelledWhetherOrNotTheMoveWorks(boolean works) throws Exception {
        Order o = rest(click(Side.BUY, "99.90", 100));
        if (!works) {
            broker.rejectNext("Not now");
        }
        CountDownLatch go = holdNextOrder();
        send(orders.decide(new Intent.Move(o.id(), px("99.80"))));
        await(reached);
        orders.cancelAll(null);
        go.countDown();
        nothingWorks();
    }

    @Test
    void anUnansweredOrderIsCancelledWhenItIsFound() throws Exception {
        broker.loseNext(true);
        send(click(Side.BUY, "99.90", 100));
        untilNotice(orders, "No answer");
        orders.cancelAll(null);
        untilNotice(orders, "Cancel accepted");
        nothingWorks();
        assertNull(click(Side.BUY, "99.90", 100).blocked());
    }

    /** Until it is found, such an order is there twice: as the account lists it, and as one on its way. */
    @ParameterizedTest
    @ValueSource(longs = {0, 2_100})
    void anUnansweredOrderThatTheAccountListsIsCancelledOnce(long untilFound) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        broker.beforeNextFind(() -> await(go));
        broker.loseNext(true);
        send(click(Side.BUY, "99.90", 100));
        untilNotice(orders, "No answer");
        List<Order> both = orders.working();
        assertEquals(List.of("SIM-1", "new-1"), both.stream().map(Order::id).toList());
        orders.cancel(both.subList(0, 1));
        untilNotice(orders, "Cancel accepted");
        AtomicInteger again = new AtomicInteger();
        broker.beforeNextCancel(again::incrementAndGet);
        orders.cancel(both.subList(1, 2));
        untilNotice(orders, "Cancelling as soon as the broker has the order");
        // A refusal in the first two seconds after a cancel is not told, so the message would stay. Later it would be told.
        Thread.sleep(untilFound);
        go.countDown();
        untilNotice(orders, "Cancel accepted");
        nothingWorks();
        assertEquals(0, again.get());
        assertNull(click(Side.BUY, "99.90", 100).blocked());
    }

    @Test
    void aMoveThatNeverArrivedStillCancelsTheOldOrder() throws Exception {
        Order o = rest(click(Side.BUY, "99.90", 100));
        broker.loseNext(false);
        send(orders.decide(new Intent.Move(o.id(), px("99.80"))));
        untilNotice(orders, "No answer");
        orders.cancelAll(null);
        until("the question", orders::needsCheck);
        assertEquals(1, broker.read("TEST").orders().size());
        orders.confirmMissing();
        nothingWorks();
    }

    @Test
    void theXWorksOnAnOrderConfirmedWhileTheButtonWasDown() throws Exception {
        CountDownLatch go = holdNextOrder();
        send(click(Side.BUY, "99.90", 100));
        List<Order> pressed = orders.working();
        assertTrue(pressed.getFirst().id().startsWith("new-"));
        go.countDown();
        until("the order", this::settled);
        orders.cancel(pressed);
        untilNotice(orders, "Cancel accepted");
        nothingWorks();
    }

    @Test
    void askingTwiceDoesNotSayThatTheCancelFailed() throws Exception {
        Order o = rest(click(Side.BUY, "99.90", 100));
        orders.cancel(List.of(o));
        untilNotice(orders, "Cancel accepted");
        orders.cancel(List.of(o));
        Thread.sleep(100);
        untilNotice(orders, "Cancel accepted");
    }

    @Test
    void theBlotterCancelsAnOrder() throws Exception {
        Order o = rest(click(Side.BUY, "99.90", 100));
        Order other = rest(click(Side.BUY, "99.91", 100));
        try (Blotter blotter = new Blotter(new Book("Test", false, broker, () -> desk), DepthFeed.none(""), null)) {
            assertTrue(blotter.canCancel());
            assertEquals("", blotter.notice().text());
            blotter.cancel(o.id());
            until("the cancel", () -> blotter.notice().text().equals("Cancel accepted"));
            until("one order", () -> orders.working().size() == 1);
            assertEquals(other.id(), orders.working().getFirst().id());
            until("the blotter", () -> blotter.day().orders().stream().anyMatch(e -> e.id().equals(o.id()) && e.status() == AccountDay.Status.CANCELLED));
        }
    }

    @Test
    void theBlotterCancelsAnOrderThatIsJustBeingMoved() throws Exception {
        Order o = rest(click(Side.BUY, "99.90", 100));
        try (OrderManager blotter = desk.manager()) {
            CountDownLatch go = holdNextOrder();
            send(orders.decide(new Intent.Move(o.id(), px("99.91"))));
            await(reached);
            blotter.cancel(o.id());
            assertEquals("Cancelling as soon as the broker has the order", blotter.notice().text());
            go.countDown();
            untilNotice(blotter, "Cancel accepted");
            nothingWorks();
        }
    }

    @Test
    void anotherWindowCanCancelAnOrderOnItsWay() throws Exception {
        try (OrderManager second = desk.manager()) {
            second.load("TEST", market);
            until("the account", () -> second.account() != null);
            CountDownLatch go = holdNextOrder();
            send(click(Side.BUY, "99.90", 100));
            await(reached);
            second.cancelAll(null);
            go.countDown();
            untilNotice(second, "Cancel accepted");
            nothingWorks();
        }
    }

    @Test
    void cancelAllDoesNotStopFlattenFromClosing() throws Exception {
        hold(100);
        CountDownLatch go = holdNextOrder();
        orders.flatten();
        await(reached);
        orders.cancelAll(null);
        go.countDown();
        fillUntil("flat", () -> held() == 0);
        untilNotice(orders, "TEST is flat");
    }

    // Feed and symbol

    @Test
    void aFeedDropBlocksNewOrdersButNotCancels() throws Exception {
        Order o = rest(click(Side.BUY, "99.95", 100));
        feed.onState(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "lost", Instant.now()));
        assertTrue(click(Side.BUY, "99.90", 100).blocked().contains("not connected"));
        orders.cancel(List.of(o));
        until("the cancel", () -> orders.working().isEmpty());
        feed.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        assertTrue(click(Side.BUY, "99.90", 100).blocked().contains("Waiting for a price"));
        quote("99.99", "100.01", "100.00");
        assertNull(click(Side.BUY, "99.90", 100).blocked());
    }

    @Test
    void anotherSymbolStartsBlocked() {
        orders.load("NEXT", new MarketState());
        assertFalse(click(Side.BUY, "99.90", 100).allowed());
        assertTrue(orders.working().isEmpty());
    }

    // Instructions and position

    @ParameterizedTest
    @CsvSource({"0,BUY,BUY", "0,SELL,SELL_SHORT", "100,BUY,BUY", "100,SELL,SELL", "-100,BUY,BUY_TO_COVER", "-100,SELL,SELL_SHORT"})
    void theInstructionTable(long position, Side side, Instruction expected) throws Exception {
        if (position != 0) {
            hold(position);
        }
        Decision d = click(side, side == Side.BUY ? "99.95" : "100.05", 100);
        assertNull(d.blocked());
        assertEquals(expected, d.request().instruction());
        rest(d);
    }

    @Test
    void oneOrderNeverCrossesZero() throws Exception {
        hold(100);
        assertTrue(click(Side.SELL, "100.05", 200).blocked().contains("Reverse"));
        Order o = rest(click(Side.SELL, "100.05", 60));
        assertNull(click(Side.SELL, "100.05", 40).blocked());
        assertTrue(click(Side.SELL, "100.05", 41).blocked().contains("Only 40 more can be sold"));
        // Moving an order does not count it twice.
        assertNull(orders.decide(new Intent.Move(o.id(), px("100.08"))).blocked());
    }

    @Test
    void coveringNeverCrossesZeroEither() throws Exception {
        hold(-100);
        assertTrue(click(Side.BUY, "99.95", 101).blocked().contains("Only 100 more can be covered"));
    }

    @Test
    void twoFastExitsCannotBothGoOut() throws Exception {
        hold(100);
        send(click(Side.SELL, "100.05", 100));
        assertFalse(click(Side.SELL, "100.06", 100).allowed());
    }

    @Test
    void whileFlatOnlyOneSideCanOpen() throws Exception {
        rest(click(Side.BUY, "99.95", 100));
        assertTrue(click(Side.SELL, "100.05", 100).blocked().contains("one side"));
        assertNull(click(Side.BUY, "99.90", 100).blocked());
    }

    @Test
    void ordersThatNoLongerFitAreFlagged() throws Exception {
        hold(100);
        rest(click(Side.SELL, "100.05", 60));
        rest(click(Side.SELL, "100.06", 40));
        assertTrue(orders.warnings().isEmpty());
        quote("100.05", "100.07", "100.06");
        until("the first sale", () -> held() == 40);
        assertTrue(orders.warnings().isEmpty());
        assertFalse(OrderRules.fits(orders.working().getFirst(), com.heuzey.genesis.feed.AccountFeed.Position.FLAT));
    }

    @Test
    void sizeAndDistanceAreUpToTheUser() {
        assertNull(click(Side.BUY, "50.00", 100_000).blocked());
        assertNull(click(Side.BUY, "150.00", 100_000, Hours.REG, true).blocked());
        assertNull(click(Side.SELL, "150.00", 100_000).blocked());
        assertTrue(click(Side.BUY, "99.95", 0).blocked().contains("quantity"));
    }

    // Short sales

    @Test
    void nothingIsCheckedForAShortSale() {
        for (Borrow borrow : Borrow.values()) {
            for (Boolean restricted : Arrays.asList(true, false, null)) {
                shorting(borrow, restricted);
                String why = borrow + " " + restricted;
                assertNull(click(Side.SELL, "100.05", 100).blocked(), why);
                assertNull(click(Side.SELL, "99.95", 100, Hours.REG, true).blocked(), why);
                assertNull(orders.decide(new Intent.Market(Side.SELL, 100, Hours.REG)).blocked(), why);
                assertNull(atQuote(Side.SELL, Intent.Quote.BID, "99.99", 2, Hours.REG).blocked(), why);
            }
        }
    }

    @Test
    void theBrokerSaysWhyAShortSaleIsNotPossible() throws Exception {
        shorting(Borrow.EASY, true);
        send(orders.decide(new Intent.Market(Side.SELL, 100, Hours.REG)));
        untilNotice(orders, "Rejected: Short sale restriction in effect");
        shorting(Borrow.NONE, false);
        send(click(Side.SELL, "100.05", 100));
        untilNotice(orders, "Rejected: No shares available to borrow");
        assertEquals(0, held());
        assertTrue(orders.working().isEmpty());
    }

    // Sessions

    @Test
    void sessionTimesIncludingBothGapsAndAnEarlyClose() {
        SessionClock clock = new SessionClock(time, d -> day);
        String[][] normal = {{"06:59", "CLOSED"}, {"07:00", "PRE"}, {"09:24", "PRE"}, {"09:25", "GAP"}, {"09:30", "REGULAR"},
                {"15:59", "REGULAR"}, {"16:00", "GAP"}, {"16:05", "AFTER"}, {"19:59", "AFTER"}, {"20:00", "CLOSED"}};
        for (String[] c : normal) {
            at(c[0]);
            assertEquals(Session.valueOf(c[1]), clock.session(), c[0]);
        }
        day = TradingDay.of(DAY, LocalTime.of(13, 0), LocalTime.of(17, 0));
        String[][] early = {{"12:59", "REGULAR"}, {"13:00", "GAP"}, {"13:05", "AFTER"}, {"17:00", "CLOSED"}};
        for (String[] c : early) {
            at(c[0]);
            assertEquals(Session.valueOf(c[1]), clock.session(), c[0]);
        }
        day = TradingDay.HOLIDAY;
        at("10:00");
        assertEquals(Session.CLOSED, clock.session());
        day = null;
        assertEquals(Session.UNKNOWN, clock.session());
        assertTrue(click(Side.BUY, "99.95", 100).blocked().contains("not known"));
    }

    @Test
    void stopsAndMarketOrdersAreBlockedOutsideRegularHours() {
        for (String t : List.of("08:00", "09:27", "16:02", "17:00", "21:00")) {
            at(t);
            assertTrue(click(Side.BUY, "100.05", 100, Hours.EXT, false).blocked().contains("Stops only work"), t);
            assertTrue(orders.decide(new Intent.Market(Side.BUY, 100, Hours.REG)).blocked().contains("Market orders only"), t);
        }
        assertTrue(click(Side.BUY, "99.95", 100, Hours.EXT, false).blocked().contains("closed"));
    }

    @Test
    void marketOrdersNeedTheRegularSelector() {
        at("10:00");
        assertNull(orders.decide(new Intent.Market(Side.BUY, 100, Hours.REG)).blocked());
        for (Side side : Side.values()) {
            assertEquals("Choose REG for market orders", orders.decide(new Intent.Market(side, 100, Hours.EXT)).blocked());
        }
    }

    @Test
    void nothingFillsInTheGapsOrBeforeAnOrdersOwnHours() throws Exception {
        at("09:27");
        rest(click(Side.BUY, "100.00", 100, Hours.EXT, false));
        quote("99.93", "99.95", "99.94");
        assertEquals(0, broker.read("TEST").position().shares().signum());
        at("08:00");
        quote("99.99", "100.01", "100.00");
        Decision waits = click(Side.BUY, "99.96", 100);
        assertEquals("BUY +100 LMT WAITS FOR OPEN", waits.label());
        rest(waits);
        quote("99.93", "99.95", "99.94");
        until("the EXT order only", () -> held() == 100);
        assertEquals(1, orders.working().size());
        at("09:30");
        quote("99.93", "99.95", "99.94");
        until("the REG order", () -> held() == 200);
    }

    @Test
    void theBlotterSeesHowEveryOrderEnded() throws Exception {
        List<AccountDay> days = new CopyOnWriteArrayList<>();
        broker.followDay(new AccountFeed.DayListener() {
            @Override
            public void onDay(AccountDay d) {
                days.add(d);
            }

            @Override
            public void onUnknown(String reason) {
            }
        });
        hold(250);
        Order resting = rest(click(Side.BUY, "99.90", 100));
        send(orders.decide(new Intent.Move(resting.id(), px("99.91"))));
        until("the move", () -> settled() && orders.working().stream().anyMatch(o -> o.price() == px("99.91")));
        orders.cancelAll(null);
        until("no orders", () -> orders.working().isEmpty());
        rest(click(Side.BUY, "99.92", 100));
        broker.refresh();
        List<AccountDay.Entry> all = days.getLast().orders();
        assertEquals(List.of(AccountDay.Status.FILLED, AccountDay.Status.REPLACED, AccountDay.Status.CANCELLED, AccountDay.Status.WORKING),
                all.stream().map(AccountDay.Entry::status).toList());
        AccountDay.Entry bought = all.getFirst();
        assertEquals(List.of(100L, 100L, 50L), bought.executions().stream().map(e -> e.shares().longValue()).toList());
        assertEquals(0, new BigDecimal("100.01").compareTo(bought.average()));
        assertEquals(DAY, days.getLast().date());
        AccountDay.Holding held = days.getLast().positions().get("TEST");
        assertEquals(new BigDecimal("250"), held.shares());
        assertEquals(0, new BigDecimal("100").compareTo(held.price()));
    }

    @Test
    void anOrderExpiresAtTheEndOfItsHours() throws Exception {
        rest(click(Side.BUY, "99.95", 100));
        rest(click(Side.BUY, "99.94", 100, Hours.EXT, false));
        at("16:01");
        quote("99.99", "100.01", "100.00");
        until("the REG order to expire", () -> orders.working().size() == 1);
        assertTrue(orders.working().getFirst().extended());
        at("20:00");
        quote("99.99", "100.01", "100.00");
        until("the EXT order to expire", () -> orders.working().isEmpty());
    }

    @Test
    void aStopThatCannotProtectShowsAWarning() throws Exception {
        hold(100);
        rest(click(Side.SELL, "99.90", 100));
        assertTrue(orders.warnings().isEmpty());
        at("15:56");
        assertEquals("STOP GOES INACTIVE AT THE CLOSE", orders.warnings().getFirst());
        at("16:01");
        assertEquals("STOP INACTIVE UNTIL REGULAR HOURS", orders.warnings().getFirst());
    }

    // Flatten and Reverse

    @ParameterizedTest
    @CsvSource({"250", "-250"})
    void flattenCancelsEverythingThenCloses(long position) throws Exception {
        hold(position);
        rest(position > 0 ? click(Side.SELL, "100.10", 250) : click(Side.BUY, "99.90", 250));
        rest(position > 0 ? click(Side.BUY, "99.90", 100) : click(Side.SELL, "100.10", 100));
        orders.flatten();
        assertTrue(click(Side.BUY, "99.95", 10).blocked().contains("Closing"));
        fillUntil("flat", () -> orders.notice().text().endsWith("TEST is flat"));
        assertEquals(0, held());
        assertTrue(orders.working().isEmpty());
    }

    @Test
    void flattenCountsAFillThatHappensDuringItsCancels() throws Exception {
        hold(100);
        rest(click(Side.BUY, "99.95", 100));
        broker.beforeNextCancel(() -> quote("99.93", "99.95", "99.94"));
        orders.flatten();
        fillUntil("flat", () -> orders.notice().text().endsWith("TEST is flat"));
        assertEquals(0, held());
    }

    @ParameterizedTest
    @CsvSource({"100", "-100"})
    void reverseEndsWithTheSameSizeOnTheOtherSide(long position) throws Exception {
        hold(position);
        rest(position > 0 ? click(Side.SELL, "100.10", 100) : click(Side.BUY, "99.90", 100));
        assertTrue(orders.reverseWouldOpen().allowed());
        orders.reverse();
        fillUntil("the other side", () -> held() == -position && orders.working().isEmpty());
    }

    @Test
    void reverseEndsFlatIfTheBrokerRefusesTheShortSale() throws Exception {
        hold(100);
        rest(click(Side.SELL, "100.10", 100));
        shorting(Borrow.NONE, false);
        assertTrue(orders.reverseWouldOpen().allowed());
        orders.reverse();
        untilNotice(orders, "Rejected: No shares available to borrow");
        assertEquals(0, held());
        assertTrue(orders.working().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"100,99.50", "-100,100.51"})
    void outsideRegularHoursFlattenUsesALimitAndNeverClaimsToBeFlatEarly(long position, String price) throws Exception {
        hold(position);
        at("17:00");
        // The market is gone by the time the order arrives, so it cannot fill.
        String[] away = position > 0 ? new String[]{"99.00", "99.02", "99.01"} : new String[]{"101.00", "101.02", "101.01"};
        rest(position > 0 ? click(Side.SELL, "100.10", 100, Hours.EXT, false) : click(Side.BUY, "99.90", 100, Hours.EXT, false));
        OrderRequest closing = new OrderRules().closing("TEST", BigDecimal.valueOf(position), Session.AFTER, market.top());
        assertEquals(Type.LIMIT, closing.type());
        assertEquals(Hours.EXT, closing.hours());
        assertEquals(px(price), closing.price());
        broker.quote(new Top("TEST", px(away[0]), px(away[1]), px(away[2]), 0, Arrival.now()));
        orders.flatten();
        untilNotice(orders, "NOT FLAT: 100 shares still open");
        assertEquals(position, held());
        assertEquals(1, orders.working().size());
        fillUntil("flat", () -> orders.notice().text().endsWith("TEST is flat"));
        assertEquals(0, held());
    }

    @Test
    void flattenKeepsYourOrdersWhenNothingCanFill() throws Exception {
        hold(100);
        rest(click(Side.SELL, "100.10", 100, Hours.EXT, false));
        rest(click(Side.BUY, "99.80", 100, Hours.EXT, false));
        at("16:02");
        int before = orders.working().size();
        orders.flatten();
        untilNotice(orders, "Nothing can fill now: session gap");
        assertEquals(before, orders.working().size());
        assertEquals(100, held());
    }

    @Test
    void flattenWorksWithoutAPriceFeedInRegularHours() throws Exception {
        hold(100);
        feed.onState(new FeedEvent.State(FeedEvent.Status.RECONNECTING, "lost", Instant.now()));
        orders.flatten();
        untilNotice(orders, "TEST is flat");
        assertEquals(0, held());
    }

    // Safety net

    @Test
    void theSimulatorRefusesBadOrdersByItself() throws Exception {
        assertRejected(new OrderRequest("TEST", Instruction.SELL, Type.LIMIT, px("100.05"), 1, Hours.REG));
        assertRejected(new OrderRequest("TEST", Instruction.BUY_TO_COVER, Type.LIMIT, px("99.95"), 1, Hours.REG));
        assertRejected(new OrderRequest("TEST", Instruction.BUY, Type.STOP, px("100.05"), 1, Hours.EXT));
        shorting(Borrow.EASY, true);
        assertRejected(new OrderRequest("TEST", Instruction.SELL_SHORT, Type.LIMIT, px("99.99"), 1, Hours.REG));
        hold(100);
        assertRejected(new OrderRequest("TEST", Instruction.SELL_SHORT, Type.LIMIT, px("100.05"), 1, Hours.REG));
        assertRejected(new OrderRequest("TEST", Instruction.SELL, Type.LIMIT, px("100.05"), 101, Hours.REG));
        at("08:00");
        assertRejected(new OrderRequest("TEST", Instruction.BUY, Type.MARKET, 0, 1, Hours.REG));
    }

    private void assertRejected(OrderRequest r) {
        assertInstanceOf(OrderGateway.Rejected.class, broker.place(r), r.toString());
    }

    @Test
    void theRateLimiterKeepsSlotsForCancels() {
        RateLimiter l = new RateLimiter(120, 20);
        for (int i = 0; i < 100; i++) {
            assertTrue(l.take(false, i));
        }
        assertFalse(l.take(false, 100));
        for (int i = 0; i < 20; i++) {
            assertTrue(l.take(true, 101));
        }
        assertFalse(l.take(true, 102));
        assertTrue(l.take(false, 61_000_000_000L));
    }

    @Test
    void aDisabledManagerSendsNothing() throws Exception {
        try (OrderDesk viewDesk = new OrderDesk(broker, broker, new OrderRules(), new SessionClock(time, d -> day),
                OrderLog.NONE, FAST, "View only"); OrderManager viewOnly = viewDesk.manager()) {
            viewOnly.load("TEST", market);
            until("the account", () -> viewOnly.account() != null);
            assertEquals("View only", viewOnly.decide(new Intent.Market(Side.BUY, 1, Hours.REG)).blocked());
        }
    }

    // Several windows

    @Test
    void twoWindowsOnOneSymbolSeeEachOthersOrders() throws Exception {
        try (OrderManager second = desk.manager()) {
            second.load("TEST", market);
            until("the account", () -> second.account() != null);
            Order o = rest(click(Side.BUY, "99.90", 100));
            until("the order in the other window", () -> second.working().stream().anyMatch(x -> x.id().equals(o.id())));
            second.cancel(List.of(o));
            until("the cancel", () -> orders.working().isEmpty() && second.working().isEmpty());
        }
        assertNotNull(orders.account());
    }

    @Test
    void anOrderWithoutAnAnswerBlocksItsSymbolInEveryWindow() throws Exception {
        try (OrderManager second = desk.manager()) {
            second.load("TEST", market);
            until("the account", () -> second.account() != null);
            broker.loseNext(false);
            send(click(Side.BUY, "99.90", 100));
            until("the block", () -> second.decide(new Intent.Click(Side.BUY, px("99.90"), 100, Hours.REG, false)).blocked() != null);
        }
    }

    @Test
    void aQuoteThatReachesTwoWindowsFillsOnce() throws Exception {
        DepthFeed watched = broker.watching(new DepthFeed() {
            private final List<DepthListener> listeners = new ArrayList<>();

            @Override
            public void subscribe(String symbol, DepthListener listener) {
                listeners.add(listener);
                feed = new DepthListener() {
                    @Override
                    public void onBook(Book book) {
                    }

                    @Override
                    public void onTop(Top top) {
                        listeners.forEach(l -> l.onTop(top));
                    }

                    @Override
                    public void onShorting(Shorting shorting) {
                    }

                    @Override
                    public void onState(FeedEvent.State state) {
                    }
                };
            }

            @Override
            public void unsubscribe(DepthListener listener) {
                listeners.remove(listener);
            }

            @Override
            public void close() {
            }
        });
        MarketState other = new MarketState();
        watched.subscribe("TEST", new MarketState());
        watched.subscribe("TEST", other);
        rest(orders.decide(new Intent.Market(Side.BUY, 250, Hours.REG)));
        // The simulator fills at most 100 shares per quote.
        long before = held();
        quote("99.98", "100.02", "100.00");
        until("a fill", () -> held() > before);
        Thread.sleep(50);
        assertEquals(before + 100, held());
        watched.unsubscribe(other);
        quote("99.98", "100.02", "100.00");
        until("the next fill", () -> held() > before + 100);
    }

    @Test
    void windowsShareTheRequestLimit() throws Exception {
        try (OrderManager second = desk.manager()) {
            second.load("TEST", market);
            until("the account", () -> second.account() != null);
            long now = System.nanoTime();
            while (desk.limiter.take(false, now)) {
                // Another window uses up the minute.
            }
            second.submit(second.decide(new Intent.Click(Side.BUY, px("99.90"), 100, Hours.REG, false)), clicks += 1_000_000_000L);
            until("the refusal", () -> second.notice().tone() == OrderManager.Tone.BAD);
            assertTrue(second.working().isEmpty());
        }
    }

    @Test
    void everyFillChimesOnceAndSaysWhatFilled() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        try (OrderManager second = desk.manager()) {
            second.load("TEST", market);
            until("the account", () -> second.account() != null);
            rest(click(Side.BUY, "99.95", 150));
            assertEquals(0, chimes.get());
            quote("99.93", "99.95", "99.94");
            untilNotice(orders, "Bought 100 of 150 TEST at 99.95");
            quote("99.92", "99.94", "99.93");
            untilNotice(orders, "Bought 150 TEST at 99.9467");
            assertEquals(OrderManager.Tone.GOOD, orders.notice().tone());
            broker.refresh();
            Thread.sleep(50);
            assertEquals(2, chimes.get());
            assertEquals("", second.notice().text());
        }
    }

    @Test
    void aFillThatBeatsTheAnswerIsNotHiddenByIt() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        for (int i = 1; i <= 20; i++) {
            int n = i;
            send(orders.decide(new Intent.Market(Side.BUY, 100, Hours.REG)));
            until("the shares", () -> held() == 100 * n && settled());
            assertEquals("Bought 100 TEST at 100.01", orders.notice().text());
            quote("99.99", "100.01", "100.00");
        }
        assertEquals(20, chimes.get());
    }

    @Test
    void flattenSaysWhatItGotAndThatItIsFlat() throws Exception {
        hold(100);
        orders.flatten();
        untilNotice(orders, "Sold 100 TEST at 99.99. TEST is flat");
    }

    @Test
    void aCancelDoesNotChime() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        orders.cancel(List.of(rest(click(Side.BUY, "99.90", 100))));
        untilNotice(orders, "Cancel accepted");
        assertEquals(0, chimes.get());
    }

    @Test
    void aFillIsToldEvenWhenItsWindowMovedOn() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        rest(click(Side.BUY, "99.95", 100));
        orders.load("OTHER", new MarketState());
        quote("99.93", "99.95", "99.94");
        untilNotice(orders, "Bought 100 TEST at 99.95");
        assertEquals(1, chimes.get());
    }

    private static AccountFeed.Activity streamed(String id, long shares) {
        return new AccountFeed.Activity("OrderFillCompleted", id, new AccountFeed.Fill("TEST", "BUY", BigDecimal.valueOf(shares), BigDecimal.valueOf(100), new BigDecimal("99.9500")));
    }

    @Test
    void aFillFromTheStreamIsToldAtOnceAndOnlyOnce() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        Order order = rest(click(Side.BUY, "99.95", 100));
        AccountFeed.Activity news = streamed(order.id(), 100);
        try (OrderManager second = desk.manager()) {
            // Both windows pass it on.
            desk.onActivity(news, orders);
            desk.onActivity(news, second);
        }
        assertEquals("Bought 100 TEST at 99.95", orders.notice().text());
        assertEquals(1, chimes.get());
        // The order list has it later.
        quote("99.93", "99.95", "99.94");
        until("the shares", () -> held() == 100);
        assertEquals(1, chimes.get());
        // An old one, once more.
        desk.onActivity(streamed(order.id(), 100), orders);
        desk.onActivity(new AccountFeed.Activity("OrderAccepted", order.id(), null), orders);
        assertEquals(1, chimes.get());
    }

    @Test
    void aFillFromTheStreamWaitsUntilItsOrderIsKnown() throws Exception {
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        desk.onActivity(streamed("4711", 100), orders);
        assertEquals(0, chimes.get());
        desk.accept("key", "4711", click(Side.BUY, "99.95", 100).request(), null, orders);
        assertEquals("Bought 100 TEST at 99.95", orders.notice().text());
        assertEquals(1, chimes.get());
    }

    @Test
    void beforeTheFirstOrderListNoFillIsNews() {
        AtomicInteger chimes = new AtomicInteger();
        try (OrderDesk fresh = new OrderDesk(broker, broker, new OrderRules(), new SessionClock(time, d -> day), OrderLog.NONE, FAST, null)) {
            fresh.onFill(chimes::incrementAndGet);
            OrderManager window = fresh.manager();
            fresh.onActivity(streamed("1", 100), window);
            fresh.tellFills(Map.of("1", streamed("1", 100).fill()), window);
            assertEquals(0, chimes.get());
            window.close();
        }
    }
}
