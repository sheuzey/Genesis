package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.List;

/**
 * Whether a stock trades, and during a halt what is known about its reopening.
 *
 * @param reason     such as "News pending", or empty if nobody said
 * @param volatility a pause of a few minutes after the price got to a limit
 * @param since      when this phase of trading, or the halt, began, or null if it was before anyone looked
 * @param earliest   when it can reopen at the earliest, or null if there is no time yet
 * @param extensions how often the pause was made longer
 * @param levels     the prices that matter for the reopening
 * @param exact      whether the exchange itself sent the range, so that it also counts after the pause was made longer
 */
public record Halt(Phase phase, String reason, boolean volatility, Instant since, Instant earliest, int extensions, List<Level> levels, boolean exact) {

    /** With a range that Genesis worked out, or none. */
    public Halt(Phase phase, String reason, boolean volatility, Instant since, Instant earliest, int extensions, List<Level> levels) {
        this(phase, reason, volatility, since, earliest, extensions, levels, false);
    }

    public enum Phase {
        TRADING,
        HALTED,
        /** Orders come in for the reopening, but nothing trades yet. */
        QUOTING
    }

    public enum Mark {
        /** The highest and lowest price at which it can reopen. */
        REOPEN_HIGH("REOPEN HIGH"), REOPEN_LOW("REOPEN LOW"),
        /** What the exchange starts from for these two. It is not where the stock is expected to open. */
        REFERENCE("REFERENCE"),
        /** The limits before the halt. */
        LIMIT_UP("LIMIT UP"), LIMIT_DOWN("LIMIT DOWN");

        private final String label;

        Mark(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** @param price in {@link Px} units */
    public record Level(Mark mark, long price) {
    }

    static Halt trading(Instant since) {
        return new Halt(Phase.TRADING, "", false, since, null, 0, List.of());
    }

    /** All that is known is that it does not trade. */
    static Halt unexplained() {
        return new Halt(Phase.HALTED, "", false, null, null, 0, List.of());
    }

    public boolean isOn() {
        return phase != Phase.TRADING;
    }

    /** In {@link Px} units, or 0 if it is not known. */
    public long price(Mark mark) {
        return levels.stream().filter(l -> l.mark == mark).mapToLong(Level::price).findFirst().orElse(0);
    }
}
