package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.chart.StockDay;
import com.heuzey.genesis.facts.MadeUpFacts;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener;
import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.orders.OrderDesk;
import com.heuzey.genesis.orders.OrderLog;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRules;
import com.heuzey.genesis.orders.SessionClock;
import com.heuzey.genesis.orders.SimulatedGateway;
import com.heuzey.genesis.orders.TradingDay;
import com.heuzey.genesis.testing.Fx;
import com.heuzey.genesis.testing.TestClock;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** The controls of the ladder, clicked as a user would, against the simulated broker. The market is 99.95 bid, 100.05 ask. */
class LadderPaneTest {

    private DepthListener feed;
    /** Whether Schwab stopped answering. */
    private volatile boolean silent;
    private final TestClock time = new TestClock();
    private final List<TradeListener> trades = new CopyOnWriteArrayList<>();
    private SimulatedGateway broker;
    private OrderDesk desk;
    private int frames;
    private OrderManager orders;
    private LadderPane ladder;
    @TempDir
    private Path folder;

    @BeforeAll
    static void toolkit() {
        Fx.start();
    }

    @BeforeEach
    void start() throws Exception {
        time.now = Instant.parse("2026-01-05T15:00:00Z");
        SessionClock clock = new SessionClock(time, TradingDay::standard);
        broker = new SimulatedGateway(clock, Duration.ZERO, 1_000);
        desk = new OrderDesk(broker, broker, new OrderRules(), clock, OrderLog.NONE, OrderManager.Timing.NORMAL, null);
        orders = desk.manager();
        DepthFeed depth = broker.watching(new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                feed = listener;
            }

            @Override
            public void unsubscribe(DepthListener listener) {
            }

            @Override
            public boolean isSilent() {
                return silent;
            }

            @Override
            public void close() {
            }
        });
        SymbolContext context = new SymbolContext();
        Fx.run(() -> {
            ladder = new LadderPane(context, depth, feed(trades), null, new Drawings(folder.resolve("drawings.json"), "test"), orders, new StockDay(noTrades(), DepthFeed.none(""), null), MadeUpFacts.facts(),
                    page -> {
                    });
            new Scene(ladder, 740, 800);
            context.load("TEST");
        });
        feed.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        feed.onShorting(new Shorting("TEST", Borrow.EASY, null, false));
        feed.onTop(new Top("TEST", px("99.95"), px("100.05"), px("100.00"), 0, Arrival.now()));
        until("the account", () -> orders.account() != null);
        Fx.run(() -> ladder.frame(1));
    }

    @AfterEach
    void stop() throws Exception {
        Fx.run(() -> ladder.close());
        desk.close();
        broker.close();
    }

    static TradeFeed noTrades() {
        return feed(new ArrayList<>());
    }

    /** @param listeners gets who listens to it */
    private static TradeFeed feed(List<TradeListener> listeners) {
        return new TradeFeed() {
            @Override
            public FeedInfo info() {
                return FeedInfo.REPLAY;
            }

            @Override
            public void subscribe(String symbol, TradeListener listener) {
                listeners.add(listener);
            }

            @Override
            public void unsubscribe(TradeListener listener) {
            }

            @Override
            public void close() {
            }
        };
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    private static <N extends Node> List<N> all(Parent in, Class<N> kind) {
        List<N> found = new ArrayList<>();
        for (Node n : in.getChildrenUnmodifiable()) {
            if (kind.isInstance(n)) {
                found.add(kind.cast(n));
            } else if (n instanceof Parent p) {
                found.addAll(all(p, kind));
            }
        }
        return found;
    }

    private ButtonBase button(String text) {
        List<ButtonBase> found = all(ladder, ButtonBase.class).stream().filter(b -> b.getText().equals(text)).toList();
        assertEquals(1, found.size(), text);
        return found.getFirst();
    }

    /** Clicks a button and returns what the ladder asks. */
    private String ask(String text) throws Exception {
        Fx.run(() -> {
            button(text).fire();
            ladder.frame(System.nanoTime());
        });
        return all(ladder, Labeled.class).stream().map(Labeled::getText).filter(t -> t != null && t.startsWith("Send ") && t.endsWith("?")).findFirst().orElse("nothing");
    }

    /** What the facts say about the prices at which the stock halts. */
    private String haltsAt(Instant now) throws Exception {
        time.now = now;
        Fx.run(() -> ladder.frame(System.nanoTime() + 1_000_000_000L * ++frames));
        List<String> texts = all(ladder, Label.class).stream().map(Label::getText).toList();
        return texts.get(texts.indexOf("HALTS AT") + 1);
    }

    @Test
    void itHaltsInRegularHoursOnly() throws Exception {
        int[] rang = {0};
        Fx.run(() -> ladder.onNearHalt(() -> rang[0]++));
        Instant noon = Instant.parse("2026-01-05T17:00:00Z");
        assertEquals("–", haltsAt(noon));
        trades.forEach(t -> t.on(new FeedEvent.Limits("TEST", px("110.00"), px("90.00"), Instant.now())));
        assertEquals("90.00–110.00", haltsAt(noon));
        assertEquals("90.00–110.00", haltsAt(Instant.parse("2026-01-05T20:59:50Z")));
        // The exchanges send nothing more then, and the last limits are still there.
        feed.onTop(new Top("TEST", px("109.90"), px("110.00"), px("109.95"), 0, Arrival.now()));
        assertEquals("–", haltsAt(Instant.parse("2026-01-05T21:00:10Z")));
        assertEquals(0, rang[0]);
        trades.forEach(t -> t.on(new FeedEvent.Limits("TEST", px("110.00"), px("90.00"), Instant.now())));
        assertEquals("90.00–110.00", haltsAt(noon));
        assertEquals(1, rang[0], "the same prices at noon");
    }

    private void type(int box, String text) throws Exception {
        Fx.run(() -> all(ladder, TextField.class).get(box).setText(text));
    }

    /** Whether the drawn ladder has any pixel of this color. */
    private boolean shows(String color) throws Exception {
        boolean[] found = {false};
        Fx.run(() -> {
            ladder.applyCss();
            ladder.layout();
            ladder.frame(System.nanoTime());
            WritableImage image = all(ladder, LadderCanvas.class).getFirst().snapshot(null, null);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    found[0] |= image.getPixelReader().getColor(x, y).equals(Color.web(color));
                }
            }
        });
        return found[0];
    }

    @Test
    void thePivotLevelsOfTheChartsHaveTheirNameOnTheirRow() throws Exception {
        assertFalse(shows(Look.PIVOT));
        Fx.run(() -> ladder.pivots(List.of(new KeyLevels.Level("PIVOT 5m", px("100.03")))));
        assertTrue(shows(Look.PIVOT));
        Fx.run(() -> ladder.pivots(List.of(new KeyLevels.Level("PIVOT 5m", px("150.00")))));
        assertFalse(shows(Look.PIVOT), "far from the prices in view");
        Fx.run(() -> ladder.pivots(List.of(new KeyLevels.Level("PIVOT 5m", px("100.03")))));
        assertTrue(shows(Look.PIVOT));
        Fx.run(() -> ladder.pivots(List.of()));
        assertFalse(shows(Look.PIVOT));
    }

    @Test
    void depthThatStoppedIsNotShownAndTheLadderSaysSo() throws Exception {
        String bidSize = "#1a4d2a";
        feed.onBook(new Book("NYSE_BOOK", "TEST", List.of(new Level(px("99.95"), 300), new Level(px("99.94"), 200)), List.of(), Arrival.now()));
        assertTrue(shows(bidSize));
        assertFalse(shows(Look.AMBER_SHADE));
        silent = true;
        assertFalse(shows(bidSize));
        assertTrue(shows(Look.AMBER_SHADE));
        silent = false;
        assertTrue(shows(bidSize), "it was only a pause");
        assertFalse(shows(Look.AMBER_SHADE));
    }

    @Test
    void theOffsetMakesBuysPayMoreAndSalesBringLess() throws Exception {
        assertEquals("Send BUY +100 LMT at 99.95?", ask("Join Bid"));
        type(1, "3");
        assertEquals("Send BUY +100 LMT at 99.98?", ask("Join Bid +3¢"));
        assertEquals("Send BUY +100 MKTBL LMT at 100.08?", ask("Buy Ask +3¢"));
        assertEquals("Send SHORT -100 MKTBL LMT at 99.92?", ask("Sell Bid -3¢"));
        assertEquals("Send SHORT -100 LMT at 100.02?", ask("Join Ask -3¢"));
        assertEquals("Send BUY +100 MKT?", ask("Buy MKT"));
        type(1, "");
        assertEquals("Send BUY +100 MKTBL LMT at 100.05?", ask("Buy Ask"));
    }

    @Test
    void anOrderWithAnOffsetFillsAtTheMarketsPrice() throws Exception {
        type(1, "10");
        Fx.run(() -> button("Auto Send: off").fire());
        Fx.run(() -> button("Buy Ask +10¢").fire());
        until("the fill", () -> orders.account().position().shares().signum() > 0);
        assertEquals(0, new BigDecimal("100.05").compareTo(orders.account().position().averagePrice()));
    }

    @Test
    void anOrderThatWaitsForSendKeepsItsPrice() throws Exception {
        type(1, "3");
        ask("Join Bid +3¢");
        type(1, "50");
        Fx.run(() -> button("Send").fire());
        until("the order", () -> orders.working().size() == 1);
        assertEquals(px("99.98"), orders.working().getFirst().price());
    }

    @Test
    void theOffsetGoesUpAndDownByACentAndStopsAtZero() throws Exception {
        List<ButtonBase> up = all(ladder, ButtonBase.class).stream().filter(b -> b.getText().equals("▲")).toList();
        List<ButtonBase> down = all(ladder, ButtonBase.class).stream().filter(b -> b.getText().equals("▼")).toList();
        assertTrue(down.get(1).isDisabled());
        Fx.run(() -> {
            up.get(1).fire();
            up.get(1).fire();
        });
        assertEquals(2, ladder.offset());
        assertEquals(100, ladder.quantity());
        Fx.run(() -> {
            down.get(1).fire();
            down.get(1).fire();
        });
        assertEquals(0, ladder.offset());
        assertTrue(down.get(1).isDisabled());
        assertNotNull(button("Join Bid"));
        type(1, "9999");
        assertTrue(up.get(1).isDisabled());
    }

    private String daysProfit() throws Exception {
        Fx.run(() -> ladder.frame(System.nanoTime()));
        Label caption = all(ladder, Label.class).stream().filter(l -> l.getText().equals("DAY P/L")).findFirst().orElseThrow();
        return ((Label) caption.getParent().getChildrenUnmodifiable().getLast()).getText();
    }

    private void waitForDaysProfit(String text) throws Exception {
        for (int i = 0; i < 500 && !daysProfit().equals(text); i++) {
            Thread.sleep(10);
        }
        assertEquals(text, daysProfit());
    }

    @Test
    void theDaysProfitStaysWhenThePositionIsGone() throws Exception {
        assertEquals("–", daysProfit());
        Fx.run(() -> button("Auto Send: off").fire());
        Fx.run(() -> button("Buy MKT").fire());
        until("the shares", () -> orders.account().position().shares().signum() > 0);
        feed.onTop(new Top("TEST", px("100.55"), px("100.65"), px("100.60"), 0, Arrival.now()));
        // Bought at the ask, and counted at the last price.
        waitForDaysProfit("+55.00");
        Fx.run(() -> button("Sell MKT").fire());
        until("the sale", () -> orders.account().position().shares().signum() == 0);
        waitForDaysProfit("+50.00");
    }
}
