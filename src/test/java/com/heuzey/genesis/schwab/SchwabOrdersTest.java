package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.Decision;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Instruction;
import com.heuzey.genesis.orders.Intent;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.orders.OrderGateway.Accepted;
import com.heuzey.genesis.orders.OrderGateway.Rejected;
import com.heuzey.genesis.orders.OrderGateway.Result;
import com.heuzey.genesis.orders.OrderGateway.Unknown;
import com.heuzey.genesis.orders.OrderLog;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.orders.OrderRequest.Type;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.SessionClock;
import com.heuzey.genesis.orders.TradingDay;
import com.heuzey.genesis.testing.FakeSchwab;
import com.heuzey.genesis.testing.FakeSchwab.Fault;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.heuzey.genesis.testing.Wait.until;
import static com.heuzey.genesis.testing.Wait.untilNotice;
import static org.junit.jupiter.api.Assertions.*;

/** Real order code against a pretend Schwab on this computer. Nothing here can reach the real one. */
class SchwabOrdersTest {

    private static final OrderManager.Timing FAST = new OrderManager.Timing(Duration.ofMillis(10), Duration.ofSeconds(3),
            Duration.ofMillis(600), Duration.ofSeconds(60), Duration.ofMillis(400));

    @TempDir
    Path folder;
    private final MemorySecretStore secrets = new MemorySecretStore();
    private final MarketState market = new MarketState();
    private FakeSchwab schwab;
    private SchwabGateway gateway;
    private SchwabAccountFeed account;
    private OrderDesk desk;
    private OrderManager orders;

    @BeforeEach
    void start() throws Exception {
        schwab = new FakeSchwab();
        secrets.logInToSchwab("SECRETTOKEN");
        gateway = gateway(schwab.uri());
        trade(Duration.ofMinutes(30));
    }

    @AfterEach
    void stop() {
        orders.close();
        desk.close();
        account.close();
        schwab.close();
    }

    // Helpers

    private SchwabGateway gateway(URI api) {
        HttpClient http = HttpClient.newHttpClient();
        SchwabAuth auth = new SchwabAuth(http, schwab.uri(), secrets, Clock.systemUTC());
        SchwabRest rest = new SchwabRest(http, schwab.uri(), auth);
        SchwabAccount number = new SchwabAccount(rest);
        if (account == null) {
            account = new SchwabAccountFeed(rest, number, Duration.ofMillis(100));
        }
        return new SchwabGateway(http, api, auth, rest, number, Duration.ofMillis(400));
    }

    /** Starts trading TEST this long after the open. The market is 99.99 bid, 100.01 ask, 100.00 last. */
    private void trade(Duration sinceOpen) throws Exception {
        if (orders != null) {
            orders.close();
            desk.close();
        }
        // Orders are matched by the time they were sent, so the clock is the real one and the market's hours move instead.
        Instant open = Instant.now().minus(sinceOpen);
        TradingDay day = new TradingDay(open.minus(Duration.ofMinutes(150)), open, open.plus(Duration.ofMinutes(390)), open.plus(Duration.ofMinutes(630)));
        SessionClock session = new SessionClock(Clock.systemUTC(), date -> day);
        desk = new OrderDesk(gateway, account, new OrderRules(), session, new OrderLog(folder, "live"), FAST, null);
        orders = desk.manager();
        orders.load("TEST", market);
        market.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        market.onShorting(new Shorting("TEST", Borrow.EASY, null, false));
        market.onTop(new Top("TEST", px("99.99"), px("100.01"), px("100.00"), 0, Arrival.now()));
        until("the account", () -> orders.account() != null);
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private Decision click(Side side, String price, Hours hours) {
        return orders.decide(new Intent.Click(side, px(price), 100, hours, false));
    }

    private void send(Decision d) {
        assertNull(d.blocked());
        orders.submit(d, System.nanoTime());
    }

    private Order only() throws InterruptedException {
        until("one order", () -> orders.working().size() == 1 && !orders.working().getFirst().id().startsWith("new-"));
        return orders.working().getFirst();
    }

    private static OrderRequest limit() {
        return new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("99.90"), 100, Hours.REG);
    }

    private static void assertJson(String expected, OrderRequest r) {
        assertEquals(Json.MAPPER.readTree(expected), Json.MAPPER.readTree(SchwabGateway.json(r)));
    }

    // What is sent

    @Test
    void writesEveryKindOfOrderTheWaySchwabReadsIt() {
        String leg = "\"orderStrategyType\":\"SINGLE\",\"orderLegCollection\":[{\"instruction\":\"%s\",\"quantity\":100,"
                + "\"instrument\":{\"symbol\":\"TEST\",\"assetType\":\"EQUITY\"}}]}";
        for (Instruction i : Instruction.values()) {
            assertJson("{\"session\":\"SEAMLESS\",\"duration\":\"DAY\",\"orderType\":\"LIMIT\",\"price\":\"99.90\"," + leg.formatted(i),
                    new OrderRequest("TEST", i, Type.LIMIT, px("99.90"), 100, Hours.EXT));
        }
        assertJson("{\"session\":\"NORMAL\",\"duration\":\"DAY\",\"orderType\":\"STOP\",\"stopPrice\":\"100.50\"," + leg.formatted("BUY"),
                new OrderRequest("TEST", Instruction.BUY, Type.STOP, px("100.50"), 100, Hours.REG));
        assertJson("{\"session\":\"NORMAL\",\"duration\":\"DAY\",\"orderType\":\"MARKET\"," + leg.formatted("SELL"),
                new OrderRequest("TEST", Instruction.SELL, Type.MARKET, 0, 100, Hours.REG));
        assertJson("{\"session\":\"NORMAL\",\"duration\":\"DAY\",\"orderType\":\"LIMIT\",\"price\":\"0.1234\"," + leg.formatted("BUY"),
                new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("0.1234"), 100, Hours.REG));
    }

    @Test
    void placesReplacesAndCancelsUnderSchwabsOrderNumbers() {
        String first = assertInstanceOf(Accepted.class, gateway.place(limit())).id();
        String second = assertInstanceOf(Accepted.class, gateway.replace(first, limit())).id();
        assertNotEquals(first, second);
        assertEquals("REPLACED", schwab.status(first));
        assertEquals(new Accepted(second), gateway.cancel(second));
        assertEquals("CANCELED", schwab.status(second));
        assertEquals(new Rejected("Order cannot be changed"), gateway.cancel(second));
        assertEquals(List.of("POST /orders", "PUT /orders/" + first, "DELETE /orders/" + second, "DELETE /orders/" + second),
                schwab.writes.stream().map(w -> w.split(" \\{")[0]).toList());
    }

    @Test
    void aRefusalKeepsSchwabsWordsButNotTheAccount() {
        schwab.next = Fault.REFUSED;
        assertEquals(new Rejected("Too many shares for account (account). Check the quantity"), gateway.place(limit()));
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"DROPPED_BEFORE", "DROPPED_AFTER", "HANGS_AFTER", "SERVER_ERROR_AFTER"})
    void anUnclearAnswerIsUnknownAndNothingIsEverSentTwice(Fault fault) {
        String id = assertInstanceOf(Accepted.class, gateway.place(limit())).id();
        for (int i = 0; i < 3; i++) {
            schwab.writes.clear();
            schwab.next = fault;
            Result r = i == 0 ? gateway.place(limit()) : i == 1 ? gateway.replace(id, limit()) : gateway.cancel(id);
            assertInstanceOf(Unknown.class, r);
            assertEquals(1, schwab.writes.size());
            id = schwab.add(SchwabGateway.json(limit()));
        }
    }

    @Test
    void anOrderWithoutANumberIsUnknown() {
        schwab.next = Fault.NO_ORDER_NUMBER;
        assertInstanceOf(Unknown.class, gateway.place(limit()));
    }

    @Test
    void whatNeverLeftIsReportedAsNotSent() throws Exception {
        FakeSchwab gone = new FakeSchwab();
        URI nobody = gone.uri();
        gone.close();
        assertEquals(new Rejected("Not sent: Schwab cannot be reached"), gateway(nobody).place(limit()));
        secrets.delete("schwab-tokens");
        SchwabGateway loggedOut = gateway(schwab.uri());
        assertTrue(assertInstanceOf(Rejected.class, loggedOut.place(limit())).reason().startsWith("Not sent: Not logged in"));
        assertTrue(schwab.writes.isEmpty());
    }

    @Test
    void findsOnlyANewOrderThatIsExactlyTheSame() throws Exception {
        Instant now = Instant.now();
        String old = schwab.add(SchwabGateway.json(limit()));
        assertEquals(old, gateway.find(limit(), now, Set.of()).orElseThrow());
        assertTrue(gateway.find(limit(), now, Set.of(old)).isEmpty());
        assertTrue(gateway.find(limit(), now.plusSeconds(60), Set.of()).isEmpty());
        for (OrderRequest other : List.of(new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("99.91"), 100, Hours.REG),
                new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("99.90"), 200, Hours.REG),
                new OrderRequest("TEST", Instruction.BUY, Type.LIMIT, px("99.90"), 100, Hours.EXT),
                new OrderRequest("TEST", Instruction.BUY_TO_COVER, Type.LIMIT, px("99.90"), 100, Hours.REG),
                new OrderRequest("TEST", Instruction.BUY, Type.STOP, px("99.90"), 100, Hours.REG))) {
            assertTrue(gateway.find(other, now, Set.of()).isEmpty());
        }
    }

    @Test
    void aPreviewPlacesNothing() throws Exception {
        assertTrue(gateway.preview(limit()).accepted());
        SchwabGateway.Preview refused = gateway.preview(new OrderRequest("TEST", Instruction.SELL_SHORT, Type.LIMIT, px("101"), 1, Hours.REG));
        assertFalse(refused.accepted());
        assertEquals(List.of("rejects: No shares to borrow in (account)"), refused.messages());
        assertTrue(schwab.writes.stream().allMatch(w -> w.startsWith("POST /previewOrder ")));
    }

    // The whole way from a click

    @Test
    void aClickIsPlacedDraggedAndCancelled() throws Exception {
        send(click(Side.BUY, "99.90", Hours.REG));
        Order first = only();
        assertEquals("WORKING", schwab.status(first.id()));
        send(orders.decide(new Intent.Move(first.id(), px("99.80"))));
        until("the new price", () -> orders.working().size() == 1 && orders.working().getFirst().price() == px("99.80")
                && !orders.working().getFirst().id().startsWith("new-"));
        Order second = only();
        assertNotEquals(first.id(), second.id());
        assertEquals("REPLACED", schwab.status(first.id()));
        orders.cancel(List.of(second));
        until("no orders", () -> orders.working().isEmpty());
        assertEquals("CANCELED", schwab.status(second.id()));
        assertEquals(3, schwab.writes.size());
    }

    @Test
    void anOrderRejectedAfterItWasAcceptedIsReported() throws Exception {
        schwab.next = Fault.REJECTED_LATER;
        send(click(Side.BUY, "99.90", Hours.REG));
        untilNotice(orders, "Rejected: Not enough buying power in (account)");
        until("no orders", () -> orders.working().isEmpty());
        assertEquals(OrderManager.Tone.BAD, orders.notice().tone());
    }

    @Test
    void anOrderSchwabIsSlowToListStillCountsAndFlattenCancelsIt() throws Exception {
        schwab.slowToList = true;
        send(click(Side.BUY, "99.90", Hours.REG));
        Order o = only();
        Thread.sleep(400);
        assertEquals(List.of(o), orders.working());
        orders.flatten();
        untilNotice(orders, "TEST is flat");
        assertEquals("CANCELED", schwab.status(o.id()));
    }

    @Test
    void anOrderWithoutAnAnswerIsFoundAndNotSentAgain() throws Exception {
        send(click(Side.BUY, "99.90", Hours.REG));
        Order before = only();
        schwab.next = Fault.DROPPED_AFTER;
        send(click(Side.BUY, "99.90", Hours.REG));
        untilNotice(orders, "The order did arrive");
        until("both orders", () -> orders.working().size() == 2);
        assertTrue(orders.working().contains(before));
        assertEquals(2, schwab.writes.size());
        assertNull(click(Side.BUY, "99.90", Hours.REG).blocked());
    }

    @Test
    void anOrderWithoutAnAnswerIsCancelledWhenItIsFound() throws Exception {
        schwab.next = Fault.DROPPED_AFTER;
        send(click(Side.BUY, "99.90", Hours.REG));
        untilNotice(orders, "No answer");
        orders.cancelAll(null);
        untilNotice(orders, "Cancel accepted");
        until("no orders", () -> orders.working().isEmpty());
        // Sent once. The cancel may go out twice, if the order was listed just before it was recognized.
        List<String> methods = schwab.writes.stream().map(w -> w.split(" ")[0]).toList();
        assertEquals("POST", methods.getFirst(), methods.toString());
        assertEquals(Set.of("DELETE"), Set.copyOf(methods.subList(1, methods.size())), methods.toString());
    }

    @Test
    void anOrderThatNeverArrivedBlocksUntilTheUserHasChecked() throws Exception {
        schwab.next = Fault.DROPPED_BEFORE;
        send(click(Side.BUY, "99.90", Hours.REG));
        until("the question", () -> orders.needsCheck());
        assertTrue(click(Side.BUY, "99.90", Hours.REG).blocked().startsWith("Blocked until"));
        assertNotNull(orders.busy());
        orders.confirmMissing();
        assertNull(orders.busy());
        until("unblocked", () -> click(Side.BUY, "99.90", Hours.REG).blocked() == null);
        assertEquals(1, schwab.writes.size());
    }

    @ParameterizedTest
    @CsvSource({"100, SELL", "-100, BUY_TO_COVER"})
    void flattenCancelsThenClosesAtMarket(long held, String instruction) throws Exception {
        schwab.hold(held, "100.00");
        String working = schwab.add("{\"session\":\"NORMAL\",\"duration\":\"GOOD_TILL_CANCEL\",\"orderType\":\"LIMIT\",\"price\":\"105.00\","
                + "\"orderLegCollection\":[{\"instruction\":\"" + instruction + "\",\"quantity\":50,\"instrument\":{\"symbol\":\"TEST\"}}]}");
        until("the order", () -> orders.working().size() == 1);
        orders.flatten();
        untilNotice(orders, "TEST is flat");
        assertEquals("CANCELED", schwab.status(working));
        assertEquals(0, schwab.position());
        assertEquals(2, schwab.writes.size());
        assertTrue(schwab.writes.get(1).contains("\"MARKET\"") && schwab.writes.get(1).contains("\"" + instruction + "\""));
    }

    @Test
    void afterHoursFlattenSendsALimitForExtendedHours() throws Exception {
        trade(Duration.ofMinutes(450));
        schwab.hold(100, "100.00");
        until("the position", () -> orders.account().position().shares().intValue() == 100);
        orders.flatten();
        untilNotice(orders, "NOT FLAT: 100 shares still open, closing order still working");
        for (String part : List.of("\"session\":\"SEAMLESS\"", "\"orderType\":\"LIMIT\"", "\"price\":\"99.50\"", "\"SELL\"")) {
            assertTrue(schwab.writes.getFirst().contains(part), part);
        }
        schwab.fill(only().id());
        untilNotice(orders, "TEST is flat");
        assertEquals(1, schwab.writes.size());
    }

    @Test
    void aClosingOrderRejectedLaterIsReportedAtOnce() throws Exception {
        schwab.hold(100, "100.00");
        until("the position", () -> orders.account().position().shares().intValue() == 100);
        schwab.next = Fault.REJECTED_LATER;
        orders.flatten();
        untilNotice(orders, "Still open. The closing order was rejected: Not enough buying power");
        // Nothing less important may replace it.
        Thread.sleep(300);
        untilNotice(orders, "Still open. The closing order was rejected: Not enough buying power");
        assertEquals(100, schwab.position());
    }

    @Test
    void reverseWaitsUntilSchwabSaysFlat() throws Exception {
        schwab.hold(100, "100.00");
        until("the position", () -> orders.account().position().shares().intValue() == 100);
        orders.reverse();
        until("the short position", () -> schwab.position() == -100);
        assertTrue(schwab.writes.get(0).contains("\"SELL\"") && schwab.writes.get(1).contains("\"SELL_SHORT\""));
        assertEquals(2, schwab.writes.size());
    }

    @ParameterizedTest
    @CsvSource({"GOOD_TILL_CANCEL, NORMAL, LMT GTC", "DAY, AM, LMT AM"})
    void ordersGenesisCannotRebuildCanBeCancelledButNotDragged(String duration, String session, String type) throws Exception {
        String id = schwab.add("{\"session\":\"" + session + "\",\"duration\":\"" + duration + "\",\"orderType\":\"LIMIT\",\"price\":\"99.00\","
                + "\"orderLegCollection\":[{\"instruction\":\"BUY\",\"quantity\":100,\"instrument\":{\"symbol\":\"TEST\"}}]}");
        Order o = only();
        assertEquals(type, o.type());
        assertEquals("Move this order in thinkorswim", orders.decide(new Intent.Move(id, px("99.10"))).blocked());
        orders.cancel(List.of(o));
        until("no orders", () -> orders.working().isEmpty());
    }

    @Test
    void afterSwitchingAwayNothingMoreIsSent() throws Exception {
        Decision d = click(Side.BUY, "99.90", Hours.REG);
        orders.unload();
        orders.submit(d, System.nanoTime());
        assertEquals("Load a symbol first", orders.decide(d.intent()).blocked());
        assertNull(orders.busy());
        Thread.sleep(200);
        assertTrue(schwab.writes.isEmpty());
    }

    @Test
    void theLogHasEveryOrderButNoAccountOrToken() throws Exception {
        send(click(Side.BUY, "99.90", Hours.REG));
        only();
        schwab.next = Fault.REFUSED;
        send(click(Side.BUY, "99.80", Hours.REG));
        untilNotice(orders, "Rejected");
        schwab.next = Fault.REJECTED_LATER;
        send(click(Side.BUY, "99.70", Hours.REG));
        untilNotice(orders, "buying power");
        String log = log();
        assertEquals(3, log.lines().filter(l -> l.contains("PLACE ")).count());
        assertTrue(log.contains("Rejected") && log.contains("REFUSED LATER"));
        for (String secret : List.of(FakeSchwab.NUMBER, FakeSchwab.HASH, "SECRETTOKEN")) {
            assertFalse(log.contains(secret));
        }
    }

    private String log() throws IOException {
        try (var files = Files.list(folder)) {
            return Files.readString(files.findFirst().orElseThrow());
        }
    }

    @Test
    void fillsChimeWhereverTheOrderWasPlacedButOldOnesDoNot() throws Exception {
        String before = schwab.add(elsewhere("TEST", "BUY"));
        schwab.fill(before);
        trade(Duration.ofMinutes(30));
        AtomicInteger chimes = new AtomicInteger();
        desk.onFill(chimes::incrementAndGet);
        send(click(Side.BUY, "99.90", Hours.REG));
        schwab.fill(only().id());
        untilNotice(orders, "Bought 100 TEST at 99.90");
        assertEquals(1, chimes.get());
        // From thinkorswim, in a stock no window shows.
        schwab.fill(schwab.add(elsewhere("OTHER", "SELL_SHORT")));
        untilNotice(orders, "Shorted 5 OTHER at 50.25");
        Thread.sleep(300);
        assertEquals(2, chimes.get());
    }

    private static String elsewhere(String symbol, String instruction) {
        return "{\"orderType\":\"LIMIT\",\"session\":\"NORMAL\",\"duration\":\"DAY\",\"price\":\"50.25\",\"orderLegCollection\":[{\"instruction\":\""
                + instruction + "\",\"quantity\":5,\"instrument\":{\"symbol\":\"" + symbol + "\",\"assetType\":\"EQUITY\"}}]}";
    }

    @Test
    void withoutAPriceForEveryShareNoneIsShown() {
        String order = "[{\"orderId\":7,\"quantity\":300,\"filledQuantity\":200,\"orderLegCollection\":[{\"instruction\":\"SELL\",\"instrument\":{\"symbol\":\"TEST\"}}],"
                + "\"orderActivityCollection\":[{\"executionLegs\":[{\"quantity\":100,\"price\":10.01}]}%s]}]";
        assertNull(SchwabMessages.fills(Json.MAPPER.readTree(order.formatted(""))).get("7").price());
        assertEquals(new BigDecimal("10.0150"), SchwabMessages.fills(Json.MAPPER.readTree(order.formatted(
                ",{\"executionLegs\":[{\"quantity\":100,\"price\":10.02}]}"))).get("7").price());
    }
}
