package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.tape.TapeInbox;
import com.heuzey.genesis.tape.TapeModel;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class AlpacaTradeFeedTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger connections = new AtomicInteger();
    private volatile Connection connection;
    private volatile boolean refuseKeys;
    private FakeWebSocketServer server;
    private AlpacaTradeFeed feed;
    private final TapeInbox inbox = new TapeInbox();
    private final TapeModel model = new TapeModel();

    @BeforeEach
    void start() throws Exception {
        server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) throws Exception {
                connections.incrementAndGet();
                c.send("[{\"T\":\"success\",\"msg\":\"connected\"}]");
                c.send(refuseKeys ? "[{\"T\":\"error\",\"code\":402,\"msg\":\"auth failed\"}]"
                        : "[{\"T\":\"success\",\"msg\":\"authenticated\"}]");
                connection = c;
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text);
                requests.add(r.path("action").asString() + " " + r.path("trades").path(0).asString());
                c.send("[{\"T\":\"subscription\"}]");
            }
        });
        HttpClient http = HttpClient.newHttpClient();
        MemorySecretStore secrets = new MemorySecretStore();
        secrets.write(AlpacaStream.KEY_ID, "ID");
        secrets.write(AlpacaStream.SECRET, "SECRET");
        feed = new AlpacaTradeFeed(FeedInfo.IEX,
                l -> AlpacaStream.connect(http, server.uri("/v2/"), "iex", secrets, l), Duration.ofMillis(50));
    }

    @AfterEach
    void stop() throws Exception {
        feed.close();
        server.close();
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
        feed.unsubscribe(old);
        feed.subscribe("NEW", inbox);
        until("live", () -> model.state().status() == Status.LIVE);
        connection.send("[" + trade("OLD", 1, "99.00") + "," + trade("NEW", 2, "10.00") + "]");
        until("the new trade", () -> model.trades() == 1);
        assertEquals(new BigDecimal("10.00"), model.row(0).price());
        assertEquals(0, old.tradesReceived());
        assertEquals(List.of("subscribe OLD", "unsubscribe OLD", "subscribe NEW"), requests);
        assertEquals(1, connections.get());
    }

    @Test
    void wrongKeysStopInsteadOfRetrying() throws Exception {
        refuseKeys = true;
        feed.subscribe("TEST", inbox);
        until("failure", () -> model.state().status() == Status.FAILED);
        assertEquals("Alpaca login failed: code 402, auth failed", model.state().detail());
        Thread.sleep(300);
        assertEquals(1, connections.get());
        refuseKeys = false;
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
        refuseKeys = true;
        assertNull(feed.connection());
        feed.connect(true);
        until("the refusal", () -> feed.connection() != null && feed.connection().status() == Status.FAILED);
        refuseKeys = false;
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
}
