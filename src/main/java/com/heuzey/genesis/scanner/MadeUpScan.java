package com.heuzey.genesis.scanner;

import com.heuzey.genesis.facts.MadeUpFacts;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.ReplayFeed;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** A few made-up stocks that move a lot, for the simulated market. */
public final class MadeUpScan implements ScanSource {

    private static final Map<String, String> NAMES = new TreeMap<>(Map.of("DEMO", "Demo Industries", "HALT", "Halted Often Holdings", "RUNR", "Runner Therapeutics", "SQZE", "Squeeze Robotics",
            "FADE", "Fading Glory Foods", "LOWF", "Low Float Energy", "NEWS", "Headline Biosciences", "QUIET", "Quiet Utilities"));

    private final Random random = new Random(3);
    /** In shares. */
    private final Map<String, Long> volumes = new HashMap<>();
    private final Map<String, Long> prices = new HashMap<>();

    /** How much it is up today, in percent, when this begins. */
    private static int change(String symbol) {
        return switch (symbol) {
            case "RUNR" -> 84;
            case "SQZE" -> 46;
            case "LOWF" -> 31;
            case "HALT" -> 25;
            case "NEWS" -> 19;
            case "FADE" -> 12;
            default -> 2;
        };
    }

    public static Map<String, Long> floats() {
        return NAMES.keySet().stream().collect(Collectors.toMap(s -> s, MadeUpFacts::shares));
    }

    @Override
    public Map<String, Listing> listings(LocalDate day) {
        Map<String, Listing> all = new HashMap<>();
        NAMES.forEach((s, name) -> all.put(s, new Listing(s, name, ReplayFeed.startsAt(s) * 100 / (100 + change(s)), 900_000, null)));
        return all;
    }

    @Override
    public synchronized Map<String, Traded> traded(Collection<String> symbols, LocalDate day) {
        Map<String, Traded> all = new HashMap<>();
        for (String s : symbols) {
            long start = ReplayFeed.startsAt(s);
            long price = prices.merge(s, start, (old, first) -> Math.clamp(old + (random.nextInt(5) - 2) * first / 200, first * 9 / 10, first * 12 / 10));
            all.put(s, new Traded(price / 100 * 100, volumes.merge(s, 2_000_000L + 250_000L * change(s), (old, first) -> old + random.nextInt(60_000)), Instant.now()));
        }
        return all;
    }

    @Override
    public Map<String, Long> volumes(Collection<String> symbols, LocalDate day) {
        return Map.of();
    }

    @Override
    public Map<String, Headline> news(Collection<String> symbols, Instant since) {
        return symbols.contains("NEWS") ? Map.of("NEWS", new Headline("made-up-scan", Instant.now(), "Headline Biosciences reports results that somebody made up", "Made up", "",
                List.of("NEWS"), null)) : Map.of();
    }
}
