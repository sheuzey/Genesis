package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.StockHalt;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.tape.TapeInbox;
import com.heuzey.genesis.tape.TapeModel;
import com.heuzey.genesis.tape.TapeRow;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.FakeWebSocketServer.Connection;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.Wait;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class AlpacaTradeFeedTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger connections = new AtomicInteger();
    private volatile Connection connection;
    private static final String NO_HALTS = "[{\"T\":\"error\",\"code\":409,\"msg\":\"insufficient subscription\"}]";
    /** What to answer about the halts just before the answer to the next request, long after they were asked for: this, or yes to this request. */
    private volatile String lateAnswer;
    private static final String WRONG_KEYS = "[{\"T\":\"error\",\"code\":402,\"msg\":\"auth failed\"}]";
    /** The answer to a login that fails, or null. */
    private volatile String refusal;
    /** What was asked about halts, and what of it the account does not have. */
    private final List<String> haltRequests = new CopyOnWriteArrayList<>();
    private volatile String refuseHalts = "none";
    private volatile boolean silentAboutHalts;
    /** What was asked about stocks without a window, and whether the account does not get them. */
    private final List<String> watches = new CopyOnWriteArrayList<>();
    private volatile boolean refuseMany;
    private volatile boolean silentAboutMany;
    /** Breaks the connection in place of an answer about them, once. */
    private volatile boolean breakOnMany;
    private final List<FeedEvent> watched = new CopyOnWriteArrayList<>();
    /** What the account gets, by channel. The answers list all of it, like Alpaca's. */
    private final Map<String, Set<String>> subscriptions = new ConcurrentSkipListMap<>();
    private FakeWebSocketServer server;
    private AlpacaTradeFeed feed;
    /** The same, but after a break the windows have the connection to themselves for as long as in the app. */
    private AlpacaTradeFeed patient;
    private final TapeInbox inbox = new TapeInbox();
    private final TapeModel model = new TapeModel();

    @BeforeEach
    void start() throws Exception {
        server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) throws Exception {
                connections.incrementAndGet();
                subscriptions.clear();
                c.send("[{\"T\":\"success\",\"msg\":\"connected\"}]");
                c.send(refusal != null ? refusal : "[{\"T\":\"success\",\"msg\":\"authenticated\"}]");
                connection = c;
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text);
                if (!r.has("trades")) {
                    haltRequests.add(text.replaceAll("[{}\"]", ""));
                    if (silentAboutHalts) {
                        return;
                    }
                    c.send(text.contains(refuseHalts) ? NO_HALTS : change(r));
                    return;
                }
                requests.add(r.path("action").asString() + " " + r.path("trades").path(0).asString());
                if (!r.has("quotes")) {
                    watches.add(r.path("action").asString() + " " + String.join(",", Json.texts(r.path("trades"))));
                    if (breakOnMany) {
                        breakOnMany = false;
                        c.drop();
                        return;
                    }
                    if (silentAboutMany) {
                        return;
                    }
                    if (refuseMany) {
                        c.send("[{\"T\":\"error\",\"code\":405,\"msg\":\"symbol limit exceeded\"}]");
                        return;
                    }
                }
                if (lateAnswer != null) {
                    c.send(lateAnswer.equals(NO_HALTS) ? NO_HALTS : change(Json.MAPPER.readTree(lateAnswer)));
                    lateAnswer = null;
                    Thread.sleep(100);
                }
                c.send(change(r));
            }
        });
        HttpClient http = HttpClient.newHttpClient();
        MemorySecretStore secrets = new MemorySecretStore();
        secrets.write(AlpacaStream.KEY_ID, "ID");
        secrets.write(AlpacaStream.SECRET, "SECRET");
        feed = feed(http, secrets, Duration.ofSeconds(2));
        patient = feed(http, secrets, Duration.ofMinutes(5));
    }

    private AlpacaTradeFeed feed(HttpClient http, MemorySecretStore secrets, Duration rest) {
        return new AlpacaTradeFeed(FeedInfo.IEX, l -> AlpacaStream.connect(http, server.uri("/v2/"), "iex", secrets, l), Duration.ofMillis(50), rest);
    }

    @AfterEach
    void stop() throws Exception {
        feed.close();
        patient.close();
        server.close();
    }

    private String change(JsonNode request) {
        request.properties().stream().filter(e -> e.getValue().isArray()).forEach(e -> {
            Set<String> all = subscriptions.computeIfAbsent(e.getKey(), k -> new ConcurrentSkipListSet<>());
            for (JsonNode s : e.getValue()) {
                if (request.path("action").asString().equals("subscribe")) {
                    all.add(s.asString());
                } else {
                    all.remove(s.asString());
                }
            }
        });
        return "[" + Json.MAPPER.valueToTree(subscriptions).toString().replaceFirst("\\{", "{\"T\":\"subscription\",") + "]";
    }

    private void until(String what, BooleanSupplier condition) throws InterruptedException {
        Wait.until(what, () -> {
            inbox.drain(model::apply);
            return condition.getAsBoolean();
        });
    }

    private static String trade(String symbol, long id, String price) {
        return "{\"T\":\"t\",\"S\":\"" + symbol + "\",\"i\":" + id + ",\"x\":\"V\",\"p\":" + price + ",\"s\":" + (id % 500 + 1)
                + ",\"c\":[\"@\",\" \"],\"t\":\"" + Instant.now() + "\",\"z\":\"C\"}";
    }

    @Test
    void aBurstOfFiveThousandTradesInASecondLosesNone() throws Exception {
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        long begin = System.nanoTime();
        for (int id = 1; id <= 5_000; id += 5) {
            StringBuilder batch = new StringBuilder("[");
            for (int i = id; i < id + 5; i++) {
                batch.append(i > id ? "," : "").append(trade("TEST", i, "10." + (1000 + i)));
            }
            connection.send(batch.append("]").toString());
        }
        assertTrue(System.nanoTime() - begin < 1_000_000_000L, "the burst itself took over a second");
        until("5,000 trades", () -> model.trades() >= 5_000);
        assertEquals(5_000, model.size());
        assertEquals(5_000, inbox.tradesReceived());
        for (int i = 0; i < 5_000; i++) {
            assertEquals(new BigDecimal("10." + (1001 + i)), model.row(i).price());
            assertEquals(BigDecimal.valueOf((i + 1) % 500 + 1), model.row(i).size());
        }
    }

    @Test
    void readsQuotesCorrectionsAndCancels() throws Exception {
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        connection.send("[{\"T\":\"q\",\"S\":\"TEST\",\"bp\":0,\"ap\":10.02,\"bs\":0,\"as\":1,\"t\":\"" + Instant.now() + "\"},"
                + trade("TEST", 1, "10.02") + "," + trade("TEST", 2, "10.01") + ","
                + "{\"T\":\"c\",\"S\":\"TEST\",\"x\":\"V\",\"oi\":1,\"ci\":9,\"cp\":10.0,\"cs\":7,\"cc\":[\"@\"]},"
                + "{\"T\":\"x\",\"S\":\"TEST\",\"x\":\"V\",\"i\":2,\"a\":\"C\"}]");
        until("the cancel", () -> model.size() == 2 && model.row(1).cancelled());
        assertEquals(new BigDecimal("10.0"), model.row(0).price());
        assertEquals(new BigDecimal("7"), model.row(0).size());
        assertEquals(0, model.unmatched());
    }

    @Test
    void colorsATradeByTheQuoteThatItMet() throws Exception {
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        // In this order: the quote that the trade left behind is here before it.
        connection.send("[{\"T\":\"q\",\"S\":\"TEST\",\"bp\":10.01,\"ap\":10.02,\"bs\":100,\"as\":100,\"t\":\"2026-12-31T15:00:00.000000100Z\"},"
                + "{\"T\":\"q\",\"S\":\"TEST\",\"bp\":10.02,\"ap\":10.03,\"bs\":100,\"as\":100,\"t\":\"2026-12-31T15:00:00.000000300Z\"},"
                + "{\"T\":\"t\",\"S\":\"TEST\",\"i\":1,\"x\":\"V\",\"p\":10.02,\"s\":100,\"c\":[\"@\"],\"t\":\"2026-12-31T15:00:00.000000200Z\",\"z\":\"C\"}]");
        until("the trade", () -> model.trades() == 1);
        assertEquals(TapeRow.Side.BUY, model.row(0).side());
    }

    @Test
    void reconnectsAndMarksTheGap() throws Exception {
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        connection.send("[" + trade("TEST", 1, "10.00") + "]");
        until("the first trade", () -> model.trades() == 1);
        connection.drop();
        until("a second connection", () -> connections.get() == 2 && model.state().status() == Status.LIVE);
        connection.send("[" + trade("TEST", 2, "10.00") + "]");
        until("the second trade", () -> model.trades() == 2);
        assertEquals(3, model.size());
        assertTrue(model.row(1).isGap());
    }

    @Test
    void changingSymbolReusesTheConnectionAndDropsTheOldSymbol() throws Exception {
        TapeInbox old = new TapeInbox();
        feed.subscribe("OLD", old);
        until("the first subscription", () -> requests.contains("subscribe OLD"));
        // As the windows do it.
        feed.subscribe("NEW", inbox);
        feed.unsubscribe(old);
        until("live", () -> model.state().status() == Status.LIVE);
        until("the old one to go", () -> requests.size() == 3);
        connection.send("[" + trade("OLD", 1, "99.00") + "," + trade("NEW", 2, "10.00") + "]");
        until("the new trade", () -> model.trades() == 1);
        assertEquals(new BigDecimal("10.00"), model.row(0).price());
        assertEquals(0, old.tradesReceived());
        assertEquals(List.of("subscribe OLD", "subscribe NEW", "unsubscribe OLD"), requests);
        assertEquals(1, connections.get());
    }

    @Test
    void aFeedThatThePlanLacksStopsAndNamesTheFreeOne() throws Exception {
        refusal = "[{\"T\":\"error\",\"code\":409,\"msg\":\"insufficient subscription\"}]";
        feed.subscribe("TEST", inbox);
        until("failure", () -> model.state().status() == Status.FAILED);
        assertEquals("Alpaca login failed: code 409, insufficient subscription. Your Alpaca plan does not include this. The free feed is iex",
                model.state().detail());
        Thread.sleep(300);
        assertEquals(1, connections.get());
    }

    @Test
    void wrongKeysStopInsteadOfRetrying() throws Exception {
        refusal = WRONG_KEYS;
        feed.subscribe("TEST", inbox);
        until("failure", () -> model.state().status() == Status.FAILED);
        assertEquals("Alpaca login failed: code 402, auth failed", model.state().detail());
        Thread.sleep(300);
        assertEquals(1, connections.get());
        refusal = null;
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
    }

    @Test
    void twoWindowsShareTheConnection() throws Exception {
        TapeInbox other = new TapeInbox();
        TapeInbox same = new TapeInbox();
        feed.subscribe("TEST", inbox);
        until("the first", () -> requests.size() == 1);
        feed.subscribe("OTHER", other);
        until("both", () -> requests.size() == 2 && model.state().status() == Status.LIVE);
        feed.subscribe("TEST", same);
        connection.send("[" + trade("TEST", 1, "10.00") + "," + trade("OTHER", 2, "20.00") + "]");
        until("the trades", () -> model.trades() == 1 && other.tradesReceived() == 1 && same.tradesReceived() == 1);
        feed.unsubscribe(same);
        feed.unsubscribe(other);
        until("the other to go", () -> requests.contains("unsubscribe OTHER"));
        connection.send("[" + trade("TEST", 3, "10.01") + "]");
        until("the next trade", () -> model.trades() == 2);
        assertEquals(1, same.tradesReceived());
        assertEquals(List.of("subscribe TEST", "subscribe OTHER", "unsubscribe OTHER"), requests);
        assertEquals(1, connections.get());
    }

    @Test
    void newKeysConnectAtOnceEvenWithoutASymbol() throws Exception {
        refusal = WRONG_KEYS;
        assertNull(feed.connection());
        feed.connect(true);
        until("the refusal", () -> feed.connection() != null && feed.connection().status() == Status.FAILED);
        refusal = null;
        feed.connect(true);
        until("the connection", () -> feed.connection().status() == Status.LIVE);
        int before = connections.get();
        // Nothing to do while it works, unless there are new keys.
        feed.connect(false);
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        assertEquals(before, connections.get());
        feed.connect(true);
        until("a new connection with the symbol", () -> connections.get() == before + 1 && requests.size() == 2);
    }

    private static String status(String symbol, String code, String reason, String at) {
        return "{\"T\":\"s\",\"S\":\"" + symbol + "\",\"sc\":\"" + code + "\",\"sm\":\"\",\"rc\":\"" + reason + "\",\"rm\":\"Some text\",\"t\":\"" + at + "\",\"z\":\"C\"}";
    }

    @Test
    void tellsAboutHaltsAndTheirReopening() throws Exception {
        MarketState m = new MarketState();
        feed.subscribe("TEST", inbox);
        feed.subscribe("TEST", m);
        until("the halts", () -> haltRequests.size() == 1);
        assertEquals(List.of("action:subscribe,statuses:[*],imbalances:[*],lulds:[*]"), haltRequests);
        connection.send("[{\"T\":\"l\",\"S\":\"TEST\",\"u\":3.24,\"d\":2.65,\"i\":\"B\",\"t\":\"2026-12-23T15:00:00Z\",\"z\":\"C\"}]");
        connection.send("[" + status("TEST", "P", "LUDP", "2026-12-23T15:01:00.5Z") + ",{\"T\":\"i\",\"S\":\"TEST\",\"p\":3.24,\"z\":\"C\",\"t\":\"2026-12-23T15:01:00.6Z\"}]");
        until("the range", () -> m.halt() != null && m.halt().price(Halt.Mark.REOPEN_HIGH) > 0);
        assertEquals("Volatility pause", m.halt().reason());
        assertEquals(34_000, m.halt().price(Halt.Mark.REOPEN_HIGH));
        assertEquals(26_500, m.halt().price(Halt.Mark.REOPEN_LOW));
        MarketState late = new MarketState();
        feed.subscribe("TEST", late);
        assertEquals(m.halt(), late.halt());
        connection.send("[" + status("TEST", "Q", "LUDP", "2026-12-23T15:01:01Z") + "," + status("TEST", "T", "LUDP", "2026-12-23T15:06:01Z") + "]");
        until("the end", () -> !m.halt().isOn());
        assertEquals(0, model.size());
    }

    @Test
    void knowsAHaltFromBeforeTheStockWasLoaded() throws Exception {
        feed.subscribe("TEST", inbox);
        until("the halts", () -> haltRequests.size() == 1);
        connection.send("[" + status("NEWS", "2", "D", "2026-12-23T15:01:00Z") + "," + trade("TEST", 1, "10.00") + "]");
        until("the trade", () -> model.trades() == 1);
        MarketState m = new MarketState();
        feed.subscribe("NEWS", m);
        assertEquals("News released", m.halt().reason());
        assertEquals(List.of(new StockHalt("NEWS", m.halt())), feed.halts(), "also without a window that shows it");
        // The message about its end was missed, but it trades.
        until("the second symbol", () -> requests.size() == 2);
        connection.send("[" + trade("NEWS", 2, "20.00").replace("\" \"", "\"Z\"") + "," + trade("TEST", 3, "10.00") + "]");
        until("a trade that was reported late", () -> model.trades() == 2);
        assertTrue(m.halt().isOn());
        connection.send("[" + trade("NEWS", 4, "20.00") + "]");
        until("the end", () -> !m.halt().isOn());
        assertFalse(feed.halts().getFirst().halt().isOn(), "listed for a few more minutes");
    }

    @Test
    void anAccountWithoutHaltsStillGetsItsTrades() throws Exception {
        refuseHalts = "statuses";
        feed.subscribe("TEST", inbox);
        until("both refusals", () -> haltRequests.size() == 2);
        assertEquals("action:subscribe,statuses:[TEST],imbalances:[TEST],lulds:[TEST]", haltRequests.getLast());
        TapeInbox other = new TapeInbox();
        feed.subscribe("OTHER", other);
        until("live", () -> requests.size() == 2 && model.state().status() == Status.LIVE);
        connection.send("[" + trade("TEST", 1, "10.00") + "," + trade("OTHER", 2, "20.00") + "]");
        until("the trades", () -> model.trades() == 1 && other.tradesReceived() == 1);
        assertEquals(1, connections.get());
        // It does not ask again for every symbol.
        assertEquals(2, haltRequests.size());
    }

    @Test
    void noAnswerAboutHaltsHoldsUpNothingForLong() throws Exception {
        silentAboutHalts = true;
        feed.subscribe("TEST", inbox);
        until("live", () -> model.state().status() == Status.LIVE && haltRequests.size() == 1);
        TapeInbox other = new TapeInbox();
        feed.subscribe("OTHER", other);
        until("the other symbol", () -> requests.size() == 2);
        assertEquals(1, connections.get());
    }

    /** Loads another stock when nobody waits for the halts any more, and answers about both. */
    private MarketState loadsWhileTheHaltsAreLate(String answer) throws Exception {
        silentAboutHalts = true;
        feed.subscribe("TEST", inbox);
        // For all stocks, and then for this one.
        until("both questions about halts", () -> haltRequests.size() == 2);
        Thread.sleep(2_200);
        silentAboutHalts = false;
        lateAnswer = answer;
        TapeInbox other = new TapeInbox();
        MarketState halts = new MarketState();
        feed.subscribe("OTHER", halts);
        feed.subscribe("OTHER", other);
        until("the other symbol", () -> requests.size() == 2 && lateAnswer == null);
        connection.send("[" + trade("OTHER", 1, "20.00") + "]");
        until("its trade", () -> other.tradesReceived() == 1);
        TapeModel tape = new TapeModel();
        until("that it is live", () -> {
            other.drain(tape::apply);
            return tape.state().status() == Status.LIVE;
        });
        assertEquals(1, connections.get());
        return halts;
    }

    @Test
    void aLateRefusalOfTheHaltsIsNotAboutTheNextStock() throws Exception {
        loadsWhileTheHaltsAreLate(NO_HALTS);
    }

    @Test
    void aLateYesToTheHaltsIsNotAboutTheNextStock() throws Exception {
        MarketState halts = loadsWhileTheHaltsAreLate("{\"action\":\"subscribe\",\"statuses\":[\"*\"],\"imbalances\":[\"*\"],\"lulds\":[\"*\"]}");
        connection.send("[" + status("OTHER", "2", "D", "2026-12-23T15:01:00Z") + "]");
        until("the halt", () -> halts.halt() != null);
    }

    @Test
    void aShareClassGoesByAlpacasNameThereAndByOursHere() throws Exception {
        refuseHalts = "*";
        MarketState m = new MarketState();
        List<FeedEvent> heard = new CopyOnWriteArrayList<>();
        feed.subscribe("BRK/B", inbox);
        feed.subscribe("BRK/B", m);
        feed.subscribe("BRK/B", heard::add);
        until("the halts", () -> haltRequests.size() == 2);
        assertEquals(List.of("subscribe BRK.B"), requests);
        assertEquals("action:subscribe,statuses:[BRK.B],imbalances:[BRK.B],lulds:[BRK.B]", haltRequests.getLast());
        connection.send("[" + trade("BRK.B", 1, "500.00") + ",{\"T\":\"l\",\"S\":\"BRK.B\",\"u\":520.5,\"d\":470.5,\"i\":\"B\",\"t\":\"2026-12-23T15:00:00Z\",\"z\":\"A\"},"
                + status("BRK.B", "2", "D", "2026-12-23T15:01:00Z") + "]");
        until("the trade and the halt", () -> model.trades() == 1 && m.halt() != null);
        assertTrue(heard.stream().anyMatch(e -> e instanceof FeedEvent.Trade t && t.symbol().equals("BRK/B")));
        assertTrue(heard.stream().anyMatch(e -> e instanceof FeedEvent.Limits l && l.symbol().equals("BRK/B")));
        List.of(inbox, m).forEach(feed::unsubscribe);
        heard.clear();
        feed.connect(true);
        until("the new connection", () -> connections.get() == 2 && requests.size() == 2);
        assertEquals("subscribe BRK.B", requests.getLast());
    }

    @Test
    void withoutAllStocksItAsksForTheOnesOnScreen() throws Exception {
        refuseHalts = "*";
        feed.subscribe("TEST", inbox);
        until("the second try", () -> haltRequests.size() == 2);
        feed.unsubscribe(inbox);
        until("the end", () -> haltRequests.size() == 3);
        assertEquals("action:unsubscribe,statuses:[TEST],imbalances:[TEST],lulds:[TEST]", haltRequests.getLast());
    }

    @Test
    void thePriceLimitsOfAStockAreKnownWhenItIsLoaded() throws Exception {
        feed.subscribe("TEST", inbox);
        until("the halts", () -> haltRequests.size() == 1);
        connection.send("[{\"T\":\"l\",\"S\":\"LATER\",\"u\":3.24,\"d\":2.65,\"i\":\"B\",\"t\":\"2026-12-23T15:00:00Z\",\"z\":\"C\"}," + trade("TEST", 1, "10.00") + "]");
        until("the trade", () -> model.trades() == 1);
        List<FeedEvent> heard = new CopyOnWriteArrayList<>();
        feed.subscribe("LATER", heard::add);
        until("live", () -> heard.size() >= 2);
        assertEquals(List.of(new FeedEvent.Limits("LATER", 32_400, 26_500, Instant.parse("2026-12-23T15:00:00Z"))),
                heard.stream().filter(e -> e instanceof FeedEvent.Limits).toList());
        // They can change while there is no connection.
        int before = connections.get();
        feed.connect(true);
        until("a new connection", () -> connections.get() == before + 1 && feed.connection().status() == Status.LIVE);
        List<FeedEvent> after = new CopyOnWriteArrayList<>();
        feed.subscribe("LATER", after::add);
        assertTrue(after.stream().noneMatch(e -> e instanceof FeedEvent.Limits), after.toString());
    }

    private long watchedTrades(String symbol) {
        return watched.stream().filter(e -> e instanceof FeedEvent.Trade t && t.symbol().equals(symbol)).count();
    }

    private boolean watches(FeedEvent.Status status) {
        return !watched.isEmpty() && watched.reversed().stream().filter(FeedEvent.State.class::isInstance).map(e -> ((FeedEvent.State) e).status()).findFirst().orElse(null) == status;
    }

    @Test
    void hearsTheTradesOfManyStocksWithoutAWindow() throws Exception {
        feed.watch(Set.of("AAA", "BRK/B", "CCC"), watched::add);
        feed.subscribe("AAA", inbox);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
        assertEquals(List.of("subscribe AAA,BRK.B,CCC"), watches);
        assertEquals("subscribe AAA", requests.getFirst(), "the window goes first");
        connection.send("[" + trade("AAA", 1, "10.00") + "," + trade("BRK.B", 2, "20.00") + "," + trade("DDD", 3, "30.00") + "]");
        until("the trades", () -> watchedTrades("AAA") == 1 && watchedTrades("BRK/B") == 1 && model.size() == 1);
        assertEquals(0, watchedTrades("DDD"));

        // The window closes, and the trades of its stock go on.
        feed.unsubscribe(inbox);
        until("no quotes", () -> subscriptions.get("quotes").isEmpty());
        assertEquals(Set.of("AAA", "BRK.B", "CCC"), subscriptions.get("trades"));

        feed.watch(Set.of("CCC", "EEE"), watched::add);
        until("the new ones", () -> subscriptions.get("trades").equals(Set.of("CCC", "EEE")));
        feed.watch(Set.of(), watched::add);
        until("none", () -> subscriptions.get("trades").isEmpty());
        assertEquals(1, connections.get());
    }

    @Test
    void endingTheWatchKeepsTheStockOfAWindow() throws Exception {
        feed.subscribe("AAA", inbox);
        feed.watch(Set.of("AAA", "BBB"), watched::add);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
        feed.watch(Set.of(), watched::add);
        until("the other one ends", () -> subscriptions.get("trades").equals(Set.of("AAA")));
        assertEquals(Set.of("AAA"), subscriptions.get("quotes"));
    }

    @Test
    void aRefusalToHearManyStocksCostsTheWindowsNothing() throws Exception {
        refuseMany = true;
        feed.subscribe("AAA", inbox);
        feed.watch(Set.of("BBB", "CCC"), watched::add);
        until("the refusal", () -> watches(FeedEvent.Status.FAILED));
        connection.send("[" + trade("AAA", 1, "10.00") + "]");
        until("the window's trade", () -> model.size() == 1);
        assertEquals(1, connections.get());
    }

    private String whyNothingIsHeard() {
        return ((FeedEvent.State) watched.reversed().stream().filter(FeedEvent.State.class::isInstance).findFirst().orElseThrow()).detail();
    }

    @Test
    void afterARefusalItAsksForAllOfThemAgain() throws Exception {
        refuseMany = true;
        feed.subscribe("AAA", inbox);
        feed.watch(Set.of("BBB"), watched::add);
        until("the refusal", () -> watches(FeedEvent.Status.FAILED));
        assertEquals("Alpaca did not accept so many stocks", whyNothingIsHeard());
        refuseMany = false;
        feed.watch(Set.of("BBB", "CCC"), watched::add);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
        assertEquals(Set.of("AAA", "BBB", "CCC"), subscriptions.get("trades"));
    }

    @Test
    void hearsTheTradesOfManyStocksBeforeAnyWindowHasOne() throws Exception {
        feed.watch(Set.of("BBB", "CCC"), watched::add);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
        assertEquals(Set.of("BBB", "CCC"), subscriptions.get("trades"));
        until("the halts of all stocks", () -> subscriptions.getOrDefault("statuses", Set.of()).equals(Set.of("*")));
        connection.send("[" + trade("BBB", 1, "10.00") + "," + status("DDD", "2", "T1", "2026-12-23T15:01:00Z") + "]");
        until("the trade and the halt", () -> watchedTrades("BBB") == 1 && feed.halts().size() == 1);
        feed.subscribe("AAA", inbox);
        until("the first window", () -> model.state().status() == Status.LIVE);
        assertEquals(1, connections.get());
    }

    @Test
    void saysWhyNoTradesOfManyStocksCome() throws Exception {
        refusal = WRONG_KEYS;
        feed.watch(Set.of("BBB"), watched::add);
        until("the refusal", () -> watches(FeedEvent.Status.FAILED));
        assertEquals("Alpaca login failed: code 402, auth failed", whyNothingIsHeard());
        watched.clear();
        feed.watch(Set.of("BBB", "CCC"), watched::add);
        assertEquals("Alpaca login failed: code 402, auth failed", whyNothingIsHeard());
        Thread.sleep(300);
        assertEquals(1, connections.get(), "asking for others does not try the wrong keys again");
        refusal = null;
        feed.connect(true);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
    }

    @Test
    void aConnectionThatBreaksBeforeTheAnswerFirstServesTheWindowsAlone() throws Exception {
        breakOnMany = true;
        patient.subscribe("AAA", inbox);
        patient.watch(Set.of("BBB", "CCC"), watched::add);
        until("the next connection", () -> connections.get() == 2 && subscriptions.getOrDefault("quotes", Set.of()).contains("AAA"));
        Thread.sleep(1_000);
        assertEquals(1, watches.size(), "it does not ask for so many again at once");
        assertEquals("The connection broke, so the ladders have it to themselves for 5 minutes", whyNothingIsHeard());
        assertEquals(2, connections.get());
    }

    @Test
    void aConnectionThatBreaksWithoutAnAnswerFirstServesTheWindowsAlone() throws Exception {
        silentAboutMany = true;
        patient.subscribe("AAA", inbox);
        patient.watch(Set.of("BBB", "CCC"), watched::add);
        until("the end of the wait", () -> watches(FeedEvent.Status.FAILED));
        assertEquals("Alpaca did not answer", whyNothingIsHeard());
        // They can come all the same.
        connection.send("[" + trade("BBB", 1, "10.00") + "]");
        until("the trade", () -> watchedTrades("BBB") == 1);
        connection.drop();
        until("the next connection", () -> connections.get() == 2 && subscriptions.getOrDefault("quotes", Set.of()).contains("AAA"));
        Thread.sleep(1_000);
        assertEquals(1, watches.size());
    }

    @Test
    void aConnectionThatBreaksSoonFirstServesTheWindowsAlone() throws Exception {
        feed.subscribe("AAA", inbox);
        feed.watch(Set.of("BBB", "CCC"), watched::add);
        until("the watch", () -> watches(FeedEvent.Status.LIVE));
        long broke = System.nanoTime();
        connection.drop();
        until("the next connection", () -> connections.get() == 2 && subscriptions.getOrDefault("quotes", Set.of()).contains("AAA"));
        assertTrue(watches(FeedEvent.Status.RECONNECTING));
        assertEquals(Set.of("AAA"), subscriptions.get("trades"));
        until("the watch again", () -> watches(FeedEvent.Status.LIVE));
        assertTrue(System.nanoTime() - broke > 1_900_000_000L);
        assertEquals(Set.of("AAA", "BBB", "CCC"), subscriptions.get("trades"));
    }
}
