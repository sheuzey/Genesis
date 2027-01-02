package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.StockHalt;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * All stocks that are halted now. The trade feed tells it at once, but only what happens while it is connected. A list of the
 * exchanges has the others, up to a minute late.
 */
public final class HaltList {

    /** May block. */
    @FunctionalInterface
    public interface Source {
        List<Halted> read() throws Exception;
    }

    /** For how long one that is over stays in the list. */
    private static final Duration ENDED = Duration.ofMinutes(5);
    /** Trades from before the halt may be reported this much later. */
    private static final Duration LATE = Duration.ofSeconds(10);
    /** The feed tells of a reopening at once. If it has not done so for this long after the time in the list, it missed it. */
    private static final Duration MISSED = Duration.ofMinutes(1);

    private final Supplier<List<StockHalt>> feed;
    private final Source exchanges;
    private final Scanner scanner;
    private final Clock clock;
    /** Null while it is closed. */
    private ScheduledExecutorService timer;
    private volatile List<Halted> listed = List.of();
    private volatile String problem = "";

    /**
     * @param exchanges the list, or null if there is none
     * @param scanner   knows which stocks trade again, and their names, or null if there is none
     */
    public HaltList(Supplier<List<StockHalt>> feed, Source exchanges, Scanner scanner) {
        this(feed, exchanges, scanner, Clock.systemUTC());
    }

    HaltList(Supplier<List<StockHalt>> feed, Source exchanges, Scanner scanner, Clock clock) {
        this.feed = feed;
        this.exchanges = exchanges;
        this.scanner = scanner;
        this.clock = clock;
    }

    /** Starts to read the list, if it does not do so already. */
    public synchronized void open() {
        if (timer == null && exchanges != null) {
            timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("halts").factory());
            timer.scheduleWithFixedDelay(this::read, 0, 1, TimeUnit.MINUTES);
        }
    }

    public synchronized void close() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
    }

    void read() {
        try {
            listed = exchanges.read();
            problem = "";
        } catch (InterruptedException e) {
            // It was closed.
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            problem = "Halts from before Genesis started may be missing: " + (e.getMessage() == null ? "no answer from Nasdaq" : e.getMessage());
        }
    }

    /** What the list does without, or empty. */
    public String problem() {
        return problem;
    }

    /** Those that are on, and after them those that ended a moment ago, each with the newest first. */
    public List<Halted> now() {
        Instant now = clock.instant();
        Map<String, Halted> all = new HashMap<>();
        for (Halted h : listed) {
            all.merge(h.symbol(), ended(h, now), (a, b) -> b.halt().since().isAfter(a.halt().since()) ? b : a);
        }
        for (StockHalt h : feed.get()) {
            Halted known = all.get(h.symbol());
            if (known == null || !isOver(h.halt(), known.halt(), now)) {
                all.put(h.symbol(), new Halted(h.symbol(), known == null ? "" : known.name(), h.halt()));
            }
        }
        return all.values().stream().filter(h -> isCurrent(h, now)).map(this::named)
                .sorted(Comparator.comparing((Halted h) -> !h.halt().isOn())
                        .thenComparing(h -> h.halt().since(), Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(Halted::symbol)).toList();
    }

    /** The list gives the time of the reopening, and does not say when that is over. */
    private static Halted ended(Halted h, Instant now) {
        Instant reopens = h.halt().earliest();
        return reopens == null || reopens.isAfter(now) ? h
                : new Halted(h.symbol(), h.name(), new Halt(Halt.Phase.TRADING, "", false, reopens, null, 0, List.of()));
    }

    /** Whether the list knows that a halt is over that is still on for the feed, because its connection was gone at the reopening. */
    private static boolean isOver(Halt told, Halt listed, Instant now) {
        if (!told.isOn() || told.since() == null || listed.isOn()) {
            return false;
        }
        Instant reopened = listed.since();
        if (!reopened.isAfter(told.since()) || reopened.plus(MISSED).isAfter(now)) {
            return false;
        }
        // The list may still have the time from before the feed heard that the pause takes longer. From the second time on, the earliest time is when it heard that.
        return told.earliest() == null || (told.extensions() > 1 ? reopened.isAfter(told.earliest().plus(LATE)) : !told.earliest().isAfter(reopened.plus(MISSED)));
    }

    private boolean isCurrent(Halted h, Instant now) {
        Instant since = h.halt().since();
        if (!h.halt().isOn()) {
            return since != null && since.isAfter(now.minus(ENDED));
        }
        return since == null || scanner == null || !scanner.hasTradedSince(h.symbol(), since.plus(LATE));
    }

    private Halted named(Halted h) {
        String name = scanner == null ? "" : scanner.name(h.symbol());
        return name.isEmpty() ? h : new Halted(h.symbol(), name, h.halt());
    }
}
