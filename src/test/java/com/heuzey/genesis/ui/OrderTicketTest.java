package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.orders.Decision;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Intent;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.orders.OrderLog;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.SessionClock;
import com.heuzey.genesis.orders.SimulatedGateway;
import com.heuzey.genesis.orders.TradingDay;
import com.heuzey.genesis.testing.Fx;
import com.heuzey.genesis.testing.TestClock;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** Asking, sending and refusing, against the simulated broker. The market starts at 99.99 bid, 100.01 ask. */
class OrderTicketTest {

    private final MarketState market = new MarketState();
    private DepthListener feed;
    private SimulatedGateway broker;
    private OrderDesk desk;
    private OrderManager orders;
    private OrderTicket ticket;
    private boolean autoSend;
    private int changes;

    @BeforeEach
    void start() throws Exception {
        TestClock time = new TestClock();
        time.now = Instant.parse("2026-01-05T15:00:00Z");
        SessionClock clock = new SessionClock(time, TradingDay::standard);
        broker = new SimulatedGateway(clock, Duration.ZERO, 1_000);
        desk = new OrderDesk(broker, broker, new OrderRules(), clock, OrderLog.NONE, OrderManager.Timing.NORMAL, null);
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
        feed.onShorting(new Shorting("TEST", Borrow.EASY, null, false));
        quote("99.99", "100.01");
        until("the account", () -> orders.account() != null);
        ticket = new OrderTicket(orders, () -> autoSend, () -> changes++);
    }

    @AfterEach
    void stop() {
        orders.close();
        desk.close();
        broker.close();
    }

    private void quote(String bid, String ask) {
        quote(bid, ask, "100.00");
    }

    private void quote(String bid, String ask, String last) {
        feed.onTop(new Top("TEST", px(bid), px(ask), px(last), 0, Arrival.now()));
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private Decision click(Side side, String price) {
        return orders.decide(new Intent.Click(side, px(price), 100, Hours.REG, false));
    }

    private Decision market(Side side) {
        return orders.decide(new Intent.Market(side, 100, Hours.REG));
    }

    private boolean place(Decision d) {
        return ticket.place(d, System.nanoTime());
    }

    private long held() {
        return orders.account().position().shares().longValue();
    }

    private void hold() throws InterruptedException {
        autoSend = true;
        assertTrue(place(market(Side.BUY)));
        until("the position", () -> {
            quote("99.99", "100.01");
            return held() == 100;
        });
        autoSend = false;
    }

    @Test
    void asksFirstAndSendsExactlyWhatWasShown() throws Exception {
        Decision shown = click(Side.BUY, "99.95");
        assertTrue(place(shown));
        assertEquals("Send BUY +100 LMT at 99.95?", ticket.question());
        assertSame(shown, ticket.waiting());
        assertTrue(orders.working().isEmpty());
        ticket.answer(true);
        assertNull(ticket.question());
        until("the order", () -> orders.working().size() == 1 && !orders.working().getFirst().id().startsWith("new-"));
        Order o = orders.working().getFirst();
        assertEquals(px("99.95"), o.price());
        assertEquals(1, orders.working().size());
    }

    @Test
    void sendsNothingWithoutAYes() {
        place(click(Side.BUY, "99.95"));
        ticket.answer(false);
        // Too late: the question is gone.
        ticket.answer(true);
        assertNull(ticket.question());
        assertTrue(orders.working().isEmpty());
    }

    @Test
    void sendsNothingWhenTheMarketMovedInTheMeantime() {
        Decision shown = click(Side.BUY, "100.00");
        place(shown);
        quote("99.95", "99.97", "99.96");
        ticket.answer(true);
        assertTrue(ticket.hint().startsWith("Not sent: "), ticket.hint());
        autoSend = true;
        assertFalse(place(shown));
        assertNull(ticket.question());
        assertTrue(orders.working().isEmpty());
    }

    @Test
    void autoSendAsksNothingAlsoForAShortSale() throws Exception {
        autoSend = true;
        assertTrue(place(click(Side.BUY, "99.95")));
        assertNull(ticket.question());
        // An order still on its way cannot be cancelled yet.
        until("the order", () -> orders.working().size() == 1 && !orders.working().getFirst().id().startsWith("new-"));
        orders.cancelAll(null);
        until("the cancel", () -> orders.working().isEmpty());
        feed.onShorting(new Shorting("TEST", Borrow.HARD, new BigDecimal("12.5"), false));
        assertTrue(place(click(Side.SELL, "100.05")));
        assertNull(ticket.question());
        until("the short sale", () -> orders.working().size() == 1 && orders.working().getFirst().instruction().equals("SELL_SHORT"));
    }

    @Test
    void withoutAutoSendAShortSaleAsksLikeAnyOtherOrder() {
        feed.onShorting(new Shorting("TEST", Borrow.HARD, new BigDecimal("12.5"), false));
        assertTrue(place(click(Side.SELL, "100.05")));
        assertEquals("Send SHORT -100 LMT at 100.05?", ticket.question());
        assertTrue(orders.working().isEmpty());
    }

    @Test
    void autoSendReversesAtOnceIntoAShortPosition() throws Exception {
        hold();
        feed.onShorting(new Shorting("TEST", Borrow.HARD, null, false));
        autoSend = true;
        ticket.reverse();
        assertNull(ticket.question());
        until("the short position", () -> {
            quote("99.99", "100.01");
            return held() == -100;
        });
    }

    @Test
    void aShortSaleGoesOutEvenIfTheBrokerWillRefuseIt() throws Exception {
        autoSend = true;
        feed.onShorting(new Shorting("TEST", Borrow.NONE, null, true));
        assertTrue(place(market(Side.SELL)));
        assertNull(ticket.question());
        until("the answer", () -> orders.notice() != null && orders.notice().text().equals("Rejected: No shares available to borrow"));
    }

    @Test
    void aReasonThatIsTooLongForTheLadderCanStillBeRead() throws Exception {
        Fx.start();
        Fx.run(() -> {
            MessageBar bar = new MessageBar(ticket);
            Label message = (Label) bar.view().getChildren().getFirst();
            new Scene(bar.view(), 360, 46);
            for (int times : new int[]{1, 12, 1}) {
                String reason = "Rejected: this order is refused. ".repeat(times).strip();
                ticket.hint(reason);
                bar.refresh();
                bar.view().applyCss();
                bar.view().layout();
                assertTrue(message.getText().contains(reason));
                assertEquals(times == 1 ? null : message.getText(), message.getTooltip() == null ? null : message.getTooltip().getText());
            }
        });
    }

    @Test
    void flattenAsksUnlessAutoSendIsOn() throws Exception {
        hold();
        ticket.flatten();
        assertEquals("Cancel all orders and close the position?", ticket.question());
        assertNull(ticket.waiting());
        ticket.answer(false);
        assertEquals(100, held());
        autoSend = true;
        ticket.flatten();
        assertNull(ticket.question());
        until("flat", () -> {
            quote("99.99", "100.01");
            return held() == 0;
        });
    }

    @Test
    void reverseSaysWhyItCannot() {
        ticket.reverse();
        assertNull(ticket.question());
        assertTrue(ticket.hint().startsWith("Cannot reverse: "), ticket.hint());
    }

    @Test
    void switchingBrokersDropsTheQuestionAndMarksNewOnesAsLive() {
        OrderManager other = desk.manager();
        other.load("TEST", market);
        place(click(Side.BUY, "99.95"));
        ticket.use(other, true);
        assertNull(ticket.question());
        ticket.answer(true);
        assertTrue(orders.working().isEmpty() && other.working().isEmpty());
        assertSame(other, ticket.orders());
        assertTrue(ticket.live());
        ticket.flatten();
        assertEquals("LIVE: Cancel all orders and close the position?", ticket.question());
        other.close();
    }

    @Test
    void extendedHoursDropAWaitingMarketOrderButKeepALimit() {
        place(market(Side.BUY));
        ticket.extendedHours();
        assertNull(ticket.question());
        assertEquals("Not sent: choose REG for market orders", ticket.hint());
        place(click(Side.BUY, "99.95"));
        ticket.extendedHours();
        assertNotNull(ticket.question());
    }

    @Test
    void newerNewsReplacesAHint() throws Exception {
        ticket.hint("Try again");
        assertEquals("Try again", ticket.hint());
        assertTrue(changes > 0);
        hold();
        assertEquals("", ticket.hint());
    }
}
