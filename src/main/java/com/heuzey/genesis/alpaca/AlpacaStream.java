package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.net.TextSocket;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** One of Alpaca's streams: trades and quotes, or news. Most accounts may hold one connection to each at a time. */
public final class AlpacaStream extends SocketStream {

    public static final URI BASE = URI.create("wss://stream.data.alpaca.markets/v2/");
    public static final String KEY_ID = "alpaca-key-id";
    public static final String SECRET = "alpaca-secret-key";
    static final String NO_KEYS = "No Alpaca keys stored";
    /** Trades and quotes of all US exchanges, which need a paid plan. Used unless the user picks another feed. */
    public static final String ALL_EXCHANGES = "sip";
    private static final int NOT_IN_PLAN = 409;

    /** Opens a logged-in stream. Runs off the UI thread, so it may read the Keychain. */
    @FunctionalInterface
    public interface Connector {
        AlpacaStream connect(Listener listener) throws Exception;
    }

    /** Wrong keys, a bad symbol, too many symbols, or something that this account does not have. */
    private static final Set<Integer> PERMANENT = Set.of(400, 402, 405, NOT_IN_PLAN, 410);

    /** What the exchanges say about halts, their reopening, and the price limits that cause some of them. */
    private static final List<String> HALTS = List.of("statuses", "imbalances", "lulds");
    private static final String ALL = "*";
    private static final String TRADES = "trades";
    /** In seconds. Alpaca answers at once, and while it waits no other stock can be loaded. So it is short for what can be left out. */
    private static final int WAIT = 15;
    private static final int SHORT_WAIT = 2;

    private static final class ErrorMessage extends IOException {
        private final int code;

        ErrorMessage(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** What came back to a request that is only an extra. */
    enum Reply {
        YES, NO,
        /** It may still come, and with it what was asked for. */
        NONE
    }

    private record Request(String action, List<String> channels, Collection<String> symbols, CompletableFuture<Void> answer) {

        /** @param all what the account gets now, by channel */
        boolean isDone(JsonNode all) {
            boolean subscribe = action.equals("subscribe");
            return channels.stream().map(c -> new HashSet<>(Json.texts(all.path(c)))).allMatch(now -> subscribe ? now.containsAll(symbols) : Collections.disjoint(now, symbols));
        }
    }

    public interface Listener {
        /**
         * @param type Alpaca's message type: {@code t} trade, {@code q} quote, {@code c} correction, {@code x} cancel,
         *             {@code s} trading status, {@code l} price limits, {@code i} imbalance, {@code n} news
         */
        void onData(String type, JsonNode message, Arrival at);

        void onLost(String reason);
    }

    private final List<String> channels;
    private final Listener listener;
    private final CompletableFuture<Void> authenticated = new CompletableFuture<>();
    /**
     * What was asked and not answered yet, oldest first. An answer does not say what it is for, but they come in this order.
     * There is more than one only if nobody waited for an answer any longer.
     */
    private final Deque<Request> open = new ArrayDeque<>();
    /** The symbols whose halts are followed, for as long as the account has that. */
    private final Set<String> halts = new HashSet<>();
    /** The symbols of the windows, and those whose trades are followed without a window. */
    private final Set<String> followed = new HashSet<>();
    private final Set<String> watched = new HashSet<>();
    /** Whether halts come for all stocks, or null before that was asked. */
    private Boolean allHalts;
    private boolean noHalts;

    private AlpacaStream(List<String> channels, Listener listener) {
        this.channels = channels;
        this.listener = listener;
    }

    /** @param feed {@code iex}, {@code sip} or {@code test} */
    public static AlpacaStream connect(HttpClient http, URI base, String feed, SecretStore secrets,
                                       Listener listener) throws Exception {
        return connect(http, base.resolve(feed), List.of(TRADES, "quotes"), secrets, listener);
    }

    /** New articles as they are published. */
    public static AlpacaStream news(HttpClient http, URI base, SecretStore secrets, Listener listener) throws Exception {
        return connect(http, base.resolve("/v1beta1/news"), List.of("news"), secrets, listener);
    }

    private static AlpacaStream connect(HttpClient http, URI address, List<String> channels, SecretStore secrets, Listener listener) throws Exception {
        Supplier<SecretStore.Missing> missing = () -> new SecretStore.Missing(NO_KEYS);
        String keyId = secrets.read(KEY_ID).orElseThrow(missing);
        String secret = secrets.read(SECRET).orElseThrow(missing);
        AlpacaStream stream = new AlpacaStream(channels, listener);
        stream.open("alpaca-" + channels.getFirst(), http, address,
                Map.of("APCA-API-KEY-ID", keyId, "APCA-API-SECRET-KEY", secret), stream.new Receiver());
        try {
            await(stream.authenticated, "login", WAIT);
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    /** Alpaca adds corrections and cancels for a symbol's trades by itself. */
    public synchronized void subscribe(String symbol) throws Exception {
        change("subscribe", channels, List.of(symbol), WAIT);
        followed.add(symbol);
    }

    public synchronized void unsubscribe(String symbol) throws Exception {
        followed.remove(symbol);
        change("unsubscribe", channels.stream().filter(c -> !c.equals(TRADES) || !watched.contains(symbol)).toList(), List.of(symbol), WAIT);
    }

    /**
     * Also follows the trades of these stocks, and no longer those that it watched before. Like the halts, they are only an
     * extra, so a refusal costs nothing else.
     *
     * @return whether the account gets them
     */
    synchronized Reply watch(Set<String> symbols) {
        List<String> more = symbols.stream().filter(s -> !watched.contains(s)).sorted().toList();
        List<String> less = watched.stream().filter(s -> !symbols.contains(s) && !followed.contains(s)).sorted().toList();
        watched.retainAll(symbols);
        // Without an answer they may still come, so they have to be ended later in any case.
        watched.addAll(more);
        Reply ended = less.isEmpty() ? Reply.YES : ask("unsubscribe", List.of(TRADES), less);
        Reply begun = more.isEmpty() ? Reply.YES : ask("subscribe", List.of(TRADES), more);
        if (begun == Reply.NO) {
            // None of them comes, so the next call has to ask for them again.
            more.forEach(watched::remove);
        }
        return begun == Reply.YES ? ended : begun;
    }

    /**
     * Also asks for the halts of a stock, on a thread of its own. Whether an account has them is not documented, so a refusal
     * costs nothing else. Only changes are sent. So it asks for the halts and price limits of all stocks if it can, because
     * they may be from before anyone looks at a stock. That is a few messages a second, and most come at the opening.
     */
    public void followHalts(String symbol) {
        Thread.ofVirtual().start(() -> {
            synchronized (this) {
                if (!hasAllHalts() && !noHalts && halts.add(symbol) && !accepts("subscribe", HALTS, List.of(symbol))) {
                    noHalts = true;
                }
            }
        });
    }

    /** The same for all stocks, while no window has one. */
    void followHalts() {
        Thread.ofVirtual().start(this::hasAllHalts);
    }

    private synchronized boolean hasAllHalts() {
        if (allHalts == null) {
            allHalts = accepts("subscribe", HALTS, List.of(ALL));
        }
        return allHalts;
    }

    public void unfollowHalts(String symbol) {
        Thread.ofVirtual().start(() -> {
            synchronized (this) {
                if (halts.remove(symbol) && !noHalts) {
                    accepts("unsubscribe", HALTS, List.of(symbol));
                }
            }
        });
    }

    private boolean accepts(String action, List<String> what, Collection<String> symbols) {
        return ask(action, what, symbols) == Reply.YES;
    }

    private Reply ask(String action, List<String> what, Collection<String> symbols) {
        try {
            change(action, what, symbols, SHORT_WAIT);
            return Reply.YES;
        } catch (ServiceException e) {
            return Reply.NO;
        } catch (Exception e) {
            return Reply.NONE;
        }
    }

    private synchronized void change(String action, List<String> what, Collection<String> symbols, int wait) throws Exception {
        Request request = new Request(action, what, symbols, new CompletableFuture<>());
        synchronized (open) {
            open.add(request);
        }
        ObjectNode message = Json.MAPPER.createObjectNode().put("action", action);
        what.forEach(c -> symbols.forEach(message.withArray(c)::add));
        send(message.toString());
        await(request.answer, action, wait);
    }

    private static void await(CompletableFuture<Void> step, String name, int seconds) throws Exception {
        try {
            step.get(seconds, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ErrorMessage m) {
                String hint = m.code == NOT_IN_PLAN ? ". Your Alpaca plan does not include this. The free feed is iex" : "";
                throw new ServiceException("Alpaca " + name + " failed: code " + m.code + ", " + m.getMessage() + hint, PERMANENT.contains(m.code));
            }
            throw new IOException("Alpaca " + name + " failed: " + e.getCause().getMessage());
        } catch (TimeoutException e) {
            throw new IOException("Alpaca " + name + " got no answer");
        }
    }

    private final class Receiver implements TextSocket.Handler {

        @Override
        public void onText(String text, Arrival at) {
            for (JsonNode message : Json.MAPPER.readTree(text)) {
                String type = message.path("T").asString("");
                switch (type) {
                    case "success" -> {
                        if (message.path("msg").asString("").equals("authenticated")) {
                            authenticated.complete(null);
                        }
                    }
                    case "subscription" -> accepted(message);
                    case "error" -> refused(new ErrorMessage(message.path("code").asInt(0), message.path("msg").asString("")));
                    default -> listener.onData(type, message, at);
                }
            }
        }

        @Override
        public void onLost(String reason, int code) {
            IOException e = new IOException(reason);
            authenticated.completeExceptionally(e);
            synchronized (open) {
                open.forEach(r -> r.answer.completeExceptionally(e));
                open.clear();
            }
            listener.onLost(reason);
        }

        private void accepted(JsonNode all) {
            synchronized (open) {
                if (open.size() > 1 && !open.getLast().isDone(all)) {
                    // A late answer to something before it.
                    open.removeFirst();
                } else if (!open.isEmpty()) {
                    open.getLast().answer.complete(null);
                    open.clear();
                }
            }
        }

        private void refused(IOException e) {
            authenticated.completeExceptionally(e);
            synchronized (open) {
                if (!open.isEmpty()) {
                    open.removeFirst().answer.completeExceptionally(e);
                }
            }
        }
    }
}
