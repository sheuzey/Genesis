package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.schwab.SchwabStream;
import tools.jackson.databind.JsonNode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Records every feed for one symbol. The raw messages go to local/ and the results to docs/feed-measurements.md. */
final class FeedRun {

    private static final long SHOW_EVERY = Duration.ofSeconds(30).toNanos();

    private final Access to;
    private final Instant started = Instant.now();
    private final Measurement m;
    private final Duration length;
    /** Ends the run early. */
    private final CountDownLatch stop = new CountDownLatch(1);
    private final CountDownLatch written = new CountDownLatch(1);

    FeedRun(Access to, String symbol, Duration length) {
        this.to = to;
        this.length = length;
        m = new Measurement(symbol, started);
    }

    /** @param feed Alpaca's feed */
    void measure(boolean useSchwab, boolean useAlpaca, String feed) throws Exception {
        Path capture = to.capture("", m.symbol, started);
        Thread onInterrupt = new Thread(this::finishEarly);
        Runtime.getRuntime().addShutdownHook(onInterrupt);
        m.note(ClockCheck.offset());
        try (BufferedWriter raw = Files.newBufferedWriter(capture);
             SchwabStream schwab = useSchwab ? schwab(raw) : null;
             AlpacaStream alpaca = useAlpaca ? alpaca(feed, raw) : null) {
            if (schwab != null) {
                subscribe(schwab, "LEVELONE_EQUITIES", "0,1,2,3,4,5,8,9,11,12,34,35,46,47,48,49");
                subscribe(schwab, "NYSE_BOOK", "0,1,2,3");
                subscribe(schwab, "NASDAQ_BOOK", "0,1,2,3");
                subscribe(schwab, "CHART_EQUITY", "0,1,2,3,4,5,6,7,8");
            }
            if (alpaca != null) {
                alpaca.subscribe(m.symbol);
            }
            Duration elapsed = listen();
            if (schwab != null) {
                m.note("Longest silence on the Schwab connection, heartbeats included: " + schwab.longestSilence().toSeconds() + " s.");
            }
            if (alpaca != null) {
                m.note("Longest silence on the Alpaca connection, pings included: " + alpaca.longestSilence().toSeconds() + " s.");
            }
            String report = m.report(elapsed);
            Path results = to.root().resolve("docs/feed-measurements.md");
            Files.createDirectories(results.getParent());
            Files.writeString(results, report, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            System.out.println(report);
            System.out.println("Added to " + results + ". Raw messages: " + capture);
        } finally {
            written.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(onInterrupt);
            } catch (IllegalStateException e) {
                // Already shutting down.
            }
        }
    }

    /** Ctrl-C keeps the results so far. */
    private void finishEarly() {
        stop.countDown();
        try {
            written.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Waits for the end, and says now and then what has come. Returns how long it took. */
    private Duration listen() throws InterruptedException {
        System.out.println("Measuring " + m.symbol + ". Press Ctrl-C to stop early and keep the results.");
        long begin = System.nanoTime();
        long end = begin + length.toNanos();
        while (System.nanoTime() < end && !stop.await(Math.min(SHOW_EVERY, end - System.nanoTime()), TimeUnit.NANOSECONDS)) {
            System.out.println("  " + Duration.ofNanos(System.nanoTime() - begin).toSeconds() + "s  " + m.counts());
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - begin);
        if (elapsed.compareTo(length) < 0) {
            m.note("Stopped early, before the planned " + length.toSeconds() + " seconds.");
        }
        return elapsed;
    }

    private SchwabStream schwab(BufferedWriter raw) throws Exception {
        m.expectSchwab();
        m.sessionHours.addAll(hours(to.rest().equityHours()));
        return to.schwabStream(new SchwabStream.Listener() {
            @Override
            public void onData(String service, JsonNode content, Arrival at) {
                m.schwab(service, content, at);
                write(raw, service, content, at);
            }

            @Override
            public void onLost(String reason) {
                lost("Schwab", reason);
            }
        });
    }

    private AlpacaStream alpaca(String feed, BufferedWriter raw) throws Exception {
        m.expectAlpaca(feed);
        return AlpacaStream.connect(to.http(), to.alpaca(), feed, to.secrets(), new AlpacaStream.Listener() {
            @Override
            public void onData(String type, JsonNode message, Arrival at) {
                m.alpaca(type, message, at);
                write(raw, "ALPACA", message, at);
            }

            @Override
            public void onLost(String reason) {
                lost("Alpaca", reason);
            }
        });
    }

    /** A refused service is part of the result, and the others go on. */
    private void subscribe(SchwabStream stream, String service, String fields) throws InterruptedException {
        try {
            stream.subscribe(service, m.symbol, fields);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            m.note("**" + e.getMessage() + "**");
            System.out.println(e.getMessage());
        }
    }

    private void lost(String provider, String reason) {
        m.note("**" + provider + " connection lost: " + reason + ".** Treat this run as incomplete.");
        stop.countDown();
    }

    private void write(BufferedWriter raw, String source, JsonNode message, Arrival at) {
        String line = Json.MAPPER.createObjectNode().put("at", at.wall().toString()).put("nanos", at.nanos())
                .put("source", source).set("message", message).toString();
        try {
            synchronized (raw) {
                raw.write(line);
                raw.newLine();
            }
        } catch (IOException e) {
            m.note("Raw capture is incomplete: writing failed.");
        }
    }

    /** Walks Schwab's market hours answer: product, then sessionHours, then a list of start and end times. */
    static List<String> hours(JsonNode answer) {
        List<String> all = new ArrayList<>();
        for (JsonNode product : answer.path("equity")) {
            product.path("sessionHours").properties().forEach(session -> {
                for (JsonNode span : session.getValue()) {
                    all.add(session.getKey() + " " + span.path("start").asString("?") + " to " + span.path("end").asString("?"));
                }
            });
        }
        return all;
    }
}
