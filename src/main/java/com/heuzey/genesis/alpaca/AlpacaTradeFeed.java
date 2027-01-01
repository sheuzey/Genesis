package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Followers;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.feed.StockHalt;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.feed.TradeListener;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.ServiceException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Alpaca trades for any number of symbols over one connection. Reconnects by itself, and reports each break in the data. */
public final class AlpacaTradeFeed implements TradeFeed {

    /** For how long a halt that is over stays in the list. */
    private static final Duration ENDED = Duration.ofMinutes(5);
    /** The stocks of the windows go first. */
    private static final Duration WINDOWS_FIRST = Duration.ofMillis(500);
    /** If a connection breaks this soon after it began to watch many stocks, that may be why. So it waits this long before it does so again. */
    private static final Duration REST = Duration.ofMinutes(5);

    private record Watch(Set<String> symbols, TradeListener listener) {
    }

    private final FeedInfo info;
    private final KeptConnection<AlpacaStream> connection;
    private final Map<String, Followers> routes = new ConcurrentHashMap<>();
    /** Also of stocks that no window shows, because a halt is only told once. */
    private final Map<String, HaltTracker> halts = new ConcurrentHashMap<>();
    /** The price limits that apply now, for the same reason. */
    private final Map<String, FeedEvent> limits = new ConcurrentHashMap<>();
    private final Duration rest;
    /** Of its own, because asking waits for an answer, and the windows must not. */
    private final Object watchLock = new Object();
    /** Trades that no window asked for, or null. */
    private volatile Watch watch;
    /** Null without a connection. */
    private volatile AlpacaStream stream;
    /** When this connection was first asked for the trades of the watch, in nanoseconds, or null. They can come before the answer does. */
    private volatile Long watching;
    /** Nothing is watched before this, in nanoseconds. Null if there is no reason to wait. */
    private volatile Long restUntil;

    public AlpacaTradeFeed(FeedInfo info, AlpacaStream.Connector connector) {
        this(info, connector, Duration.ofSeconds(1), REST);
    }

    AlpacaTradeFeed(FeedInfo info, AlpacaStream.Connector connector, Duration firstRetry, Duration rest) {
        this.info = info;
        this.rest = rest;
        this.connection = new KeptConnection<>("alpaca-control", new Link(connector), firstRetry);
    }

    @Override
    public FeedInfo info() {
        return info;
    }

    @Override
    public synchronized void subscribe(String symbol, TradeListener listener) {
        Followers route = routes.computeIfAbsent(symbol, s -> new Followers(halt(s), limits.get(s)));
        route.add(listener);
        connection.follow(symbol, route::on);
    }

    /** How the connection is doing, or null before it was needed. */
    public FeedEvent.State connection() {
        return connection.overall();
    }

    @Override
    public boolean isSilent() {
        return connection.isSilent();
    }

    @Override
    public void watch(Set<String> symbols, TradeListener listener) {
        Watch wanted = symbols.isEmpty() ? null : new Watch(Set.copyOf(symbols), listener);
        watch = wanted;
        AlpacaStream now = stream;
        if (now != null) {
            Thread.ofVirtual().start(() -> watch(now));
        } else if (wanted != null) {
            FeedEvent.State state = connection.overall();
            boolean failed = state != null && state.status() == FeedEvent.Status.FAILED;
            tell(wanted, failed ? FeedEvent.Status.FAILED : FeedEvent.Status.RECONNECTING, failed ? state.detail() : "");
        }
        if (wanted != null) {
            // Without a symbol in any window nobody else asks for a connection.
            connection.stay();
        }
    }

    /** @param why the trades of the watch do not come, or empty while they only have to wait for the connection */
    private void tell(Watch wanted, FeedEvent.Status status, String why) {
        wanted.listener.on(new FeedEvent.State(status, !why.isEmpty() ? why
                : rests() > 0 ? "The connection broke, so the ladders have it to themselves for " + rest.toMinutes() + " minutes" : "Connecting"));
    }

    /** Asks for what is to be watched now. */
    private void watch(AlpacaStream on) {
        synchronized (watchLock) {
            Watch wanted = watch;
            if (on != stream) {
                return;
            }
            if (wanted != null) {
                on.followHalts();
            }
            if (rests() > 0) {
                if (wanted != null) {
                    tell(wanted, FeedEvent.Status.RECONNECTING, "");
                }
                return;
            }
            restUntil = null;
            if (wanted == null) {
                on.watch(Set.of());
                watching = null;
                return;
            }
            boolean isFirst = watching == null;
            if (isFirst) {
                watching = System.nanoTime();
            }
            AlpacaStream.Reply reply = on.watch(wanted.symbols.stream().map(ShareClass::withDot).collect(Collectors.toSet()));
            if (on != stream) {
                return;
            }
            if (isFirst && reply == AlpacaStream.Reply.NO) {
                // So nothing that happens now is because of them.
                watching = null;
            }
            switch (reply) {
                case YES -> wanted.listener.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
                case NO -> tell(wanted, FeedEvent.Status.FAILED, "Alpaca did not accept so many stocks");
                case NONE -> tell(wanted, FeedEvent.Status.FAILED, "Alpaca did not answer");
            }
        }
    }

    /** For how long nothing is watched yet, in nanoseconds. */
    private long rests() {
        Long until = restUntil;
        return until == null ? 0 : Math.max(0, until - System.nanoTime());
    }

    private void connected(AlpacaStream now) {
        stream = now;
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(WINDOWS_FIRST);
                if (watch != null) {
                    watch(now);
                }
                long wait = rests();
                if (wait > 0) {
                    Thread.sleep(TimeUnit.NANOSECONDS.toMillis(wait) + 1);
                    if (watch != null) {
                        watch(now);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void disconnected() {
        Long began = watching;
        if (began != null && System.nanoTime() - began < rest.toNanos()) {
            restUntil = System.nanoTime() + rest.toNanos();
        }
        stream = null;
        watching = null;
        Watch wanted = watch;
        if (wanted != null) {
            tell(wanted, FeedEvent.Status.RECONNECTING, "");
        }
    }

    public void connect(boolean evenIfConnected) {
        if (evenIfConnected) {
            // The user breaks it, and not the trades.
            watching = null;
            restUntil = null;
        }
        connection.connect(evenIfConnected);
    }

    @Override
    public synchronized void unsubscribe(TradeListener listener) {
        routes.forEach((symbol, route) -> {
            if (route.remove(listener)) {
                routes.remove(symbol);
                connection.unfollow(symbol);
            }
        });
    }

    @Override
    public void close() {
        routes.clear();
        watch = null;
        connection.close();
    }

    private void deliver(String type, JsonNode message, Arrival at) {
        FeedEvent event = AlpacaMessages.parse(type, message, at);
        if (event != null) {
            deliver(event);
        }
        if (event instanceof FeedEvent.Trade t) {
            Watch watched = watch;
            if (watched != null && watched.symbols.contains(t.symbol())) {
                watched.listener.on(t);
            }
            HaltTracker tracker = halts.get(t.symbol());
            if (tracker != null && AlpacaMessages.isNew(message) && tracker.traded(t.time())) {
                deliver(halt(t.symbol()));
            }
        } else if (event == null || event instanceof FeedEvent.Limits) {
            String symbol = AlpacaMessages.symbol(message);
            if (event != null) {
                limits.put(symbol, event);
            }
            if (AlpacaMessages.halt(halts.computeIfAbsent(symbol, s -> new HaltTracker()), type, message)) {
                deliver(halt(symbol));
            }
        }
    }

    private void deliver(FeedEvent event) {
        Followers route = routes.get(symbolOf(event));
        if (route != null) {
            route.on(event);
        }
    }

    /** Only changes are sent, so a stock that was halted before Genesis connected is missing. */
    @Override
    public List<StockHalt> halts() {
        Instant recent = Instant.now().minus(ENDED);
        List<StockHalt> all = new ArrayList<>();
        halts.forEach((symbol, tracker) -> {
            Halt h = tracker.halt();
            if (h != null && (h.isOn() || h.since() != null && h.since().isAfter(recent))) {
                all.add(new StockHalt(symbol, h));
            }
        });
        return all;
    }

    /** What is known about it, or null. */
    private FeedEvent halt(String symbol) {
        HaltTracker tracker = halts.get(symbol);
        return tracker == null || tracker.halt() == null ? null : new FeedEvent.HaltChange(symbol, tracker.halt());
    }

    private static String symbolOf(FeedEvent event) {
        return switch (event) {
            case FeedEvent.Trade t -> t.symbol();
            case FeedEvent.Quote q -> q.symbol();
            case FeedEvent.Correction c -> c.symbol();
            case FeedEvent.Cancel c -> c.symbol();
            case FeedEvent.HaltChange h -> h.symbol();
            case FeedEvent.Limits l -> l.symbol();
            case FeedEvent.State s -> "";
        };
    }

    private final class Link implements KeptConnection.Link<AlpacaStream> {
        private final AlpacaStream.Connector connector;

        Link(AlpacaStream.Connector connector) {
            this.connector = connector;
        }

        @Override
        public AlpacaStream connect(KeptConnection.Session session) throws Exception {
            // They may have changed without a connection, and only changes are sent.
            limits.clear();
            disconnected();
            AlpacaStream opened;
            try {
                opened = connector.connect(listener(session));
            } catch (Exception e) {
                Watch wanted = watch;
                if (wanted != null && session.isCurrent()) {
                    tell(wanted, ServiceException.isPermanent(e) ? FeedEvent.Status.FAILED : FeedEvent.Status.RECONNECTING, e instanceof IOException && e.getMessage() != null ? e.getMessage() : "");
                }
                throw e;
            }
            connected(opened);
            return opened;
        }

        private AlpacaStream.Listener listener(KeptConnection.Session session) {
            return new AlpacaStream.Listener() {
                @Override
                public void onData(String type, JsonNode message, Arrival at) {
                    if (session.isCurrent()) {
                        deliver(type, message, at);
                    }
                }

                @Override
                public void onLost(String reason) {
                    if (session.isCurrent()) {
                        disconnected();
                    }
                    session.lost(reason);
                }
            };
        }

        @Override
        public void subscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.subscribe(ShareClass.withDot(symbol));
            stream.followHalts(ShareClass.withDot(symbol));
        }

        @Override
        public void unsubscribe(AlpacaStream stream, String symbol) throws Exception {
            stream.unsubscribe(ShareClass.withDot(symbol));
            stream.unfollowHalts(ShareClass.withDot(symbol));
        }
    }
}
