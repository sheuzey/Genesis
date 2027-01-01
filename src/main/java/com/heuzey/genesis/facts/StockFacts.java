package com.heuzey.genesis.facts;

import com.heuzey.genesis.secrets.SecretStore;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * What matters about a stock beside its price. One for all windows. Nothing here blocks: what is not known yet is read in
 * the background, and is there when somebody asks again.
 */
public final class StockFacts {

    /** May block. */
    @FunctionalInterface
    public interface Source<T> {
        /** Null if it has nothing about this stock. */
        T read(String symbol) throws Exception;
    }

    public enum State {
        LOADING, KNOWN,
        /** The source has nothing about this stock. */
        NOTHING,
        /** The user has not set this source up. */
        UNUSED, FAILED
    }

    /**
     * @param value   null unless it is known. It can be from before a failure
     * @param problem what went wrong or what the user has to do, or empty
     */
    public record Fact<T>(State state, T value, String problem) {
        static <T> Fact<T> loading() {
            return new Fact<>(State.LOADING, null, "");
        }
    }

    private static final Duration RETRY = Duration.ofMinutes(1);

    private final class Kind<T> {

        /** @param until when to read it again, in nanoseconds. Nobody does while it is being read */
        private record Kept<T>(Fact<T> fact, long until, boolean isReading) {
        }

        private final Source<T> source;
        private final long lasts;
        private final Map<String, Kept<T>> known = new HashMap<>();

        /** @param source null if there is none */
        Kind(Source<T> source, Duration lasts) {
            this.source = source;
            this.lasts = lasts.toNanos();
        }

        Fact<T> of(String symbol) {
            if (source == null) {
                return new Fact<>(State.NOTHING, null, "");
            }
            synchronized (this) {
                Kept<T> kept = known.get(symbol);
                if (kept != null && (kept.isReading || kept.until - System.nanoTime() > 0)) {
                    return kept.fact;
                }
                known.put(symbol, new Kept<>(kept == null ? Fact.loading() : kept.fact, 0, true));
            }
            background.execute(() -> read(symbol));
            synchronized (this) {
                // Empty again if the keys changed in between.
                return known.containsKey(symbol) ? known.get(symbol).fact : Fact.loading();
            }
        }

        private void read(String symbol) {
            Fact<T> found;
            long wait = lasts;
            try {
                T value = source.read(symbol);
                found = new Fact<>(value == null ? State.NOTHING : State.KNOWN, value, "");
            } catch (SecretStore.Missing e) {
                found = new Fact<>(State.UNUSED, null, e.getMessage());
            } catch (Exception e) {
                T before;
                synchronized (this) {
                    before = known.containsKey(symbol) ? known.get(symbol).fact.value : null;
                }
                found = new Fact<>(before == null ? State.FAILED : State.KNOWN, before, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                wait = RETRY.toNanos();
            }
            synchronized (this) {
                known.put(symbol, new Kept<>(found, System.nanoTime() + wait, false));
            }
        }

        synchronized void forget() {
            known.values().removeIf(k -> !k.isReading);
        }
    }

    private final Executor background;
    private final Kind<Shares> shares;
    private final Kind<Shorts> shorts;
    private final Kind<Split> split;
    private final Kind<Dilution> dilution;

    /** Each source can be null, if there is none. */
    public StockFacts(Source<Shares> shares, Source<Shorts> shorts, Source<Split> split, Source<Dilution> dilution) {
        this(shares, shorts, split, dilution, task -> Thread.ofVirtual().name("facts").start(task));
    }

    StockFacts(Source<Shares> shares, Source<Shorts> shorts, Source<Split> split, Source<Dilution> dilution, Executor background) {
        this.background = background;
        this.shares = new Kind<>(shares, Duration.ofHours(6));
        this.shorts = new Kind<>(shorts, Duration.ofHours(6));
        this.split = new Kind<>(split, Duration.ofHours(1));
        // An offering is often filed while the stock runs.
        this.dilution = new Kind<>(dilution, Duration.ofMinutes(5));
    }

    public Fact<Shares> shares(String symbol) {
        return shares.of(symbol);
    }

    public Fact<Shorts> shorts(String symbol) {
        return shorts.of(symbol);
    }

    /** The next reverse split if one is announced, or else the last one. */
    public Fact<Split> split(String symbol) {
        return split.of(symbol);
    }

    public Fact<Dilution> dilution(String symbol) {
        return dilution.of(symbol);
    }

    /** For when the user has changed a key. */
    public void retry() {
        shares.forget();
        shorts.forget();
        split.forget();
        dilution.forget();
    }
}
