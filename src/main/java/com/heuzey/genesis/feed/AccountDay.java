package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * What one account did in a day, in all symbols and wherever the orders were placed.
 *
 * @param date      in New York
 * @param orders    those that are still open, and those that were entered, filled or ended on this day
 * @param positions by symbol. The broker decides whether it lists one that was closed today
 * @param asOf      {@link System#nanoTime} from just before reading began
 */
public record AccountDay(LocalDate date, List<Entry> orders, Map<String, Holding> positions, long asOf) {

    public enum Status {
        WORKING, FILLED, CANCELLED, REPLACED, EXPIRED, REJECTED, UNKNOWN
    }

    /** Some shares that filled together. */
    public record Execution(BigDecimal shares, BigDecimal price, Instant at) {
    }

    /**
     * One order.
     *
     * @param instruction as in {@link AccountFeed.Order}
     * @param type        as in {@link AccountFeed.Order}
     * @param price       the limit or stop in {@link Px} units, or 0 if it has none
     * @param executions  how it filled. They can cover fewer shares than {@code filled} if the broker left something out
     * @param entered     null if the broker did not say
     * @param ended       null while it is open, or if the broker did not say
     * @param reason      why it was turned down, or empty
     */
    public record Entry(String id, String symbol, String instruction, String type, long price, boolean extended, BigDecimal ordered,
                        BigDecimal filled, List<Execution> executions, Status status, Instant entered, Instant ended, String reason) {

        public boolean isBuy() {
            return instruction.startsWith("BUY");
        }

        /** False if the broker did not give a price for every share. */
        public boolean isPriced() {
            return executions.stream().map(Execution::shares).reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(filled) == 0;
        }

        /** The average price of all fills, or null without one for every share. */
        public BigDecimal average() {
            return filled.signum() <= 0 || !isPriced() ? null : executions.stream().map(e -> e.shares.multiply(e.price))
                    .reduce(BigDecimal.ZERO, BigDecimal::add).divide(filled, 4, RoundingMode.HALF_UP);
        }

        /** When it filled last, ended or was entered, whichever says most about it now. Null if the broker gave no time. */
        public Instant latest() {
            return !executions.isEmpty() ? executions.getLast().at : ended != null ? ended : entered;
        }

        private boolean belongsTo(LocalDate day) {
            return status == Status.WORKING || isOn(entered, day) || isOn(ended, day) || executions.stream().anyMatch(e -> isOn(e.at, day));
        }
    }

    /**
     * A position.
     *
     * @param shares  negative when short
     * @param price   what one is worth now, or null if the broker did not say
     * @param dayGain today's profit or loss as the broker has it, or null if it gave none
     */
    public record Holding(BigDecimal shares, BigDecimal price, BigDecimal dayGain) {
    }

    /** Leaves out the orders that have nothing to do with this day. */
    public static AccountDay of(LocalDate date, List<Entry> all, Map<String, Holding> positions, long asOf) {
        return new AccountDay(date, all.stream().filter(e -> e.belongsTo(date)).toList(), Map.copyOf(positions), asOf);
    }

    public static boolean isOn(Instant time, LocalDate day) {
        return time != null && time.atZone(FeedInfo.MARKET).toLocalDate().equals(day);
    }
}
