package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.net.TextSocket;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.Wait;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeptConnectionTest {

    private static final class Stream extends SocketStream {
        Stream(URI address) throws Exception {
            open("test", HttpClient.newHttpClient(), address, Map.of(), new TextSocket.Handler() {
                @Override
                public void onText(String text, Arrival at) {
                }

                @Override
                public void onLost(String reason, int code) {
                }
            });
        }
    }

    private final FakeWebSocketServer server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
        @Override
        public void connected(FakeWebSocketServer.Connection c, String head) {
        }

        @Override
        public void received(FakeWebSocketServer.Connection c, String text) {
        }
    });

    private final AtomicInteger connects = new AtomicInteger();
    private final AtomicInteger subscribes = new AtomicInteger();
    private volatile boolean away;
    private volatile boolean refusesForNow;
    private final KeptConnection<Stream> connection = new KeptConnection<>("test-control", new KeptConnection.Link<>() {
        @Override
        public Stream connect(KeptConnection.Session session) throws Exception {
            connects.incrementAndGet();
            if (away) {
                throw new IOException("away");
            }
            return new Stream(server.uri("/"));
        }

        @Override
        public void subscribe(Stream stream, String symbol) throws Exception {
            subscribes.incrementAndGet();
            if (refusesForNow) {
                throw new IOException("not now");
            }
        }

        @Override
        public void unsubscribe(Stream stream, String symbol) {
        }

        @Override
        public boolean isRefusal(Exception e) {
            return true;
        }
    }, Duration.ofMillis(10));

    KeptConnectionTest() throws IOException {
    }

    private static KeptConnection.Patience patience(int silent, int dead, int unknown, int steady) {
        return new KeptConnection.Patience(Duration.ofMillis(20), Duration.ofMillis(silent), Duration.ofMillis(dead), Duration.ofMillis(unknown),
                Duration.ofMillis(steady));
    }

    private final CountDownLatch busy = new CountDownLatch(1);

    /** Writes down what is asked, in order. The symbol BUSY takes until its latch opens. */
    private KeptConnection<Stream> logging(List<String> log, Duration firstRetry, KeptConnection.Patience patience) {
        return new KeptConnection<>("test-control", new KeptConnection.Link<>() {
            @Override
            public Stream connect(KeptConnection.Session session) throws Exception {
                log.add("connect");
                return new Stream(server.uri("/"));
            }

            @Override
            public void subscribe(Stream stream, String symbol) throws Exception {
                log.add("+" + symbol);
                if (symbol.equals("BUSY")) {
                    busy.await();
                }
            }

            @Override
            public void unsubscribe(Stream stream, String symbol) {
                log.add("-" + symbol);
            }

            @Override
            public boolean isRefusal(Exception e) {
                return true;
            }
        }, firstRetry, patience);
    }

    @Test
    void aServerThatHangsIsNoticedAndThenReplaced() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        // A first retry of a minute shows that a connection that was fine is replaced at once.
        try (KeptConnection<Stream> kept = logging(log, Duration.ofMinutes(1), patience(200, 600, 60_000, 100))) {
            kept.follow("A", s -> { });
            Wait.until("the connection", () -> log.equals(List.of("connect", "+A")));
            Thread.sleep(500);
            assertFalse(kept.isSilent(), "it answers pings although nothing else comes");
            server.answersPings(false);
            Wait.until("the silence", kept::isSilent);
            assertEquals(List.of("connect", "+A"), log, "it may still come back by itself");
            Wait.until("a new connection", () -> log.equals(List.of("connect", "+A", "connect", "+A")));
            assertFalse(kept.isSilent());
        }
    }

    @Test
    void aServerThatNeverAnswersPingsGetsMoreTime() throws Exception {
        server.answersPings(false);
        List<String> log = new CopyOnWriteArrayList<>();
        try (KeptConnection<Stream> kept = logging(log, Duration.ofMillis(10), patience(50, 100, 700, 60_000))) {
            kept.follow("A", s -> { });
            Wait.until("the connection", () -> log.contains("+A"));
            Thread.sleep(300);
            assertFalse(kept.isSilent(), "it may just have nothing to say");
            assertEquals(List.of("connect", "+A"), log);
            Wait.until("a new connection", () -> log.size() >= 4);
        }
    }

    @Test
    void theNewSymbolIsAskedForBeforeTheOldOneIsDropped() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        try (KeptConnection<Stream> kept = logging(log, Duration.ofMillis(10), KeptConnection.Patience.NORMAL)) {
            kept.follow("OLD", s -> { });
            Wait.until("the old one", () -> log.contains("+OLD"));
            kept.follow("BUSY", s -> { });
            Wait.until("something to do", () -> log.contains("+BUSY"));
            kept.unfollow("OLD");
            kept.follow("NEW", s -> { });
            busy.countDown();
            Wait.until("both", () -> log.size() == 5);
            assertEquals(List.of("connect", "+OLD", "+BUSY", "+NEW", "-OLD"), log);
        }
    }

    @AfterEach
    void stop() throws IOException {
        connection.close();
        server.close();
    }

    /** How often this grows in that time. */
    private static int in(Duration time, AtomicInteger count) throws InterruptedException {
        int before = count.get();
        Thread.sleep(time);
        return count.get() - before;
    }

    @Test
    void changingSymbolsWhileTheServerIsAwayDoesNotAddTries() throws Exception {
        away = true;
        for (int i = 0; i < 20; i++) {
            connection.follow("S" + i, s -> { });
            connection.unfollow("S" + (i - 1));
        }
        Wait.until("the first tries", () -> connects.get() >= 20);
        // The longest wait is 32 times the first one, so 320 ms.
        Thread.sleep(700);
        int tries = in(Duration.ofMillis(1000), connects);
        assertTrue(tries >= 1 && tries <= 5, tries + " tries");
        away = false;
        Wait.until("the connection", () -> connection.overall().status() == FeedEvent.Status.LIVE);
        assertEquals(0, in(Duration.ofMillis(400), connects));
    }

    @Test
    void oneSymbolLessIsNoReasonToConnect() throws Exception {
        away = true;
        connection.follow("A", s -> { });
        connection.follow("B", s -> { });
        Wait.until("the longer waits", () -> connects.get() >= 7);
        int before = connects.get();
        connection.unfollow("A");
        Thread.sleep(50);
        assertEquals(before, connects.get());
        Wait.until("the next try all the same", () -> connects.get() > before);
        connection.unfollow("B");
        Wait.until("the end", () -> connection.overall() == null);
        assertEquals(0, in(Duration.ofMillis(700), connects));
    }

    @Test
    void symbolsRefusedForNowDoNotAddTriesToEachOther() throws Exception {
        refusesForNow = true;
        connection.follow("A", s -> { });
        connection.follow("B", s -> { });
        connection.follow("C", s -> { });
        // Each 100 ms all three are asked for once.
        Thread.sleep(500);
        int asked = in(Duration.ofMillis(1000), subscribes);
        assertTrue(asked >= 6 && asked <= 36, asked + " times");
        assertEquals(1, connects.get());
    }
}
