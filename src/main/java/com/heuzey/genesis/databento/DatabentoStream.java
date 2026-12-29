package com.heuzey.genesis.databento;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.LiveStream;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.secrets.SecretStore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One of Databento's live connections, for one stock. A plan allows ten at a time. What happened before now can only be asked
 * for when a connection begins, and without that a stock that hardly trades would show nothing for minutes. So each stock
 * has a connection of its own.
 *
 * <p>The connection is not encrypted; Databento has no other. The key is never sent: it only answers a puzzle with it.
 */
public final class DatabentoStream implements LiveStream {

    /** Trades and quotes from the two official feeds of all US exchanges. */
    static final String DATASET = "EQUS.SIP";
    public static final String KEY = "databento-key";
    static final String NO_KEY = "No Databento key stored";
    public static final InetSocketAddress ADDRESS = InetSocketAddress.createUnresolved("equs-sip.lsg.databento.com", 13000);

    /** The live data. */
    private static final List<String> LIVE = List.of("trades", "cmbp-1", "mbp-1");
    /**
     * What also comes from the past, so that nothing is missing at first: the last quote of each exchange, halts and price
     * limits. The quotes of each second go on, and so put right what a slow connection made Databento leave out.
     */
    static final List<String> REPLAYED = List.of("bbo-1m", "bbo-1s", "status", "statistics");
    /** The minutes cover all but this, which the seconds do. */
    private static final Duration NEWEST_MINUTES = Duration.ofSeconds(90);

    private static final int HEARTBEAT_SECONDS = 5;
    private static final int WAIT = 15;
    /** Bursts wait here instead of making Databento skip quotes. */
    private static final int RECEIVE_BUFFER = 4 << 20;
    private static final int KEY_END = 5;

    // System messages.
    private static final int ACCEPTED = 1;
    static final int REPLAYED_ALL = 3;
    // Errors.
    private static final int SKIPPED = 7;
    /** Wrong or switched off key, an unknown symbol, or data that this account does not have. */
    private static final Set<Integer> PERMANENT = Set.of(1, 2, 4, 5);

    /** Opens a stream that is logged in. Runs off the UI thread, so it may read the Keychain. */
    @FunctionalInterface
    interface Connector {
        DatabentoStream connect(Listener listener) throws Exception;
    }

    interface Listener {
        /** @param record only good during this call */
        void onRecord(DbnRecord record, Arrival at);

        void onLost(String reason);
    }

    private final Socket socket;
    private final DbnReader reader;
    private final Listener listener;
    private final CompletableFuture<Void> accepted = new CompletableFuture<>();
    private int acknowledged;
    /** Databento says what is wrong and then hangs up. */
    private String error;
    private volatile long lastHeard = System.nanoTime();
    private volatile boolean closing;

    private DatabentoStream(Socket socket, DbnReader reader, Listener listener) {
        this.socket = socket;
        this.reader = reader;
        this.listener = listener;
    }

    static DatabentoStream connect(InetSocketAddress address, SecretStore secrets, Listener listener) throws Exception {
        String key = secrets.read(KEY).orElseThrow(() -> new SecretStore.Missing(NO_KEY));
        if (key.length() <= KEY_END) {
            throw new ServiceException("This is not a Databento key", true);
        }
        Socket socket = new Socket();
        try {
            socket.setReceiveBufferSize(RECEIVE_BUFFER);
            socket.setTcpNoDelay(true);
            // Looked up each time, because it can change.
            socket.connect(new InetSocketAddress(address.getHostString(), address.getPort()), WAIT * 1000);
            socket.setSoTimeout(WAIT * 1000);
            DatabentoStream stream = new DatabentoStream(socket, new DbnReader(socket.getInputStream()), listener);
            stream.logIn(key);
            socket.setSoTimeout(0);
            return stream;
        } catch (SocketTimeoutException e) {
            socket.close();
            throw new IOException("Databento gave no answer");
        } catch (Exception e) {
            socket.close();
            throw e;
        }
    }

    private void logIn(String key) throws IOException {
        String puzzle;
        do {
            puzzle = fields(reader.line()).get("cram");
        } while (puzzle == null);
        send("auth=" + answer(puzzle, key) + "|dataset=" + DATASET + "|encoding=dbn|ts_out=0|heartbeat_interval_s=" + HEARTBEAT_SECONDS);
        Map<String, String> answer = fields(reader.line());
        if (!"1".equals(answer.get("success"))) {
            String why = answer.getOrDefault("error", "no reason given");
            // A connection that just broke can still count for a while.
            boolean full = why.toLowerCase(Locale.ROOT).contains("connection limit");
            throw new ServiceException("Databento login failed: " + why, !full);
        }
    }

    static String answer(String puzzle, String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest((puzzle + "|" + key).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash) + "-" + key.substring(key.length() - KEY_END);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> fields(String line) {
        Map<String, String> fields = new HashMap<>();
        for (String field : line.strip().split("\\|")) {
            int equals = field.indexOf('=');
            if (equals > 0) {
                fields.put(field.substring(0, equals), field.substring(equals + 1));
            }
        }
        return fields;
    }

    private void send(String text) throws IOException {
        socket.getOutputStream().write((text + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** Starts the data of one stock. Call it once. */
    void follow(String symbol, Instant now) throws Exception {
        for (String schema : LIVE) {
            send(request(schema, symbol));
        }
        for (String schema : REPLAYED) {
            Instant from = now.minus(NEWEST_MINUTES);
            // 0 is as far back as there is, up to a day.
            send(request(schema, symbol) + "|start=" + (schema.equals("bbo-1s") ? from.getEpochSecond() * 1_000_000_000L : 0));
        }
        send("start_session=1");
        Thread.ofPlatform().daemon().name("databento-" + symbol).start(this::read);
        try {
            accepted.get(WAIT, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException("Databento did not start the data");
        } catch (TimeoutException e) {
            throw new IOException("Databento gave no answer");
        }
    }

    private static String request(String schema, String symbol) {
        return "schema=" + schema + "|stype_in=raw_symbol|symbols=" + symbol;
    }

    private void read() {
        String reason = "Databento closed the connection";
        try {
            reader.header();
            for (DbnRecord r = reader.next(); r != null; r = reader.next()) {
                lastHeard = reader.arrival().nanos();
                switch (r.type()) {
                    case DbnRecord.ERROR -> error(r);
                    case DbnRecord.SYSTEM -> {
                        if (r.u8(r.length() - 1) == ACCEPTED && ++acknowledged == LIVE.size() + REPLAYED.size()) {
                            accepted.complete(null);
                        }
                        listener.onRecord(r, reader.arrival());
                    }
                    default -> {
                        // Data proves it too, if the messages about that ever change.
                        accepted.complete(null);
                        listener.onRecord(r, reader.arrival());
                    }
                }
            }
        } catch (IOException e) {
            reason = "Databento's connection broke";
        } catch (RuntimeException e) {
            reason = "Databento's data could not be read: " + e.getClass().getSimpleName();
        }
        if (error != null) {
            reason = error;
        }
        accepted.completeExceptionally(new IOException(reason));
        if (!closing) {
            close();
            listener.onLost(reason);
        }
    }

    private void error(DbnRecord r) {
        // The number and whether it is the last message are in the last two bytes.
        int code = r.u8(r.length() - 2);
        if (code == SKIPPED) {
            return;
        }
        error = "Databento: " + r.text(16, r.length() - 18);
        accepted.completeExceptionally(new ServiceException(error, PERMANENT.contains(code)));
    }

    /** Databento sends a sign of life by itself. */
    @Override
    public void ping() {
    }

    @Override
    public Duration silence() {
        return Duration.ofNanos(System.nanoTime() - lastHeard);
    }

    @Override
    public void close() {
        closing = true;
        try {
            socket.close();
        } catch (IOException e) {
            // It is gone either way.
        }
    }
}
