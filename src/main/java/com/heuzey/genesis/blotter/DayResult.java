package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Execution;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What one day's trades in one stock made, before fees. Shares held from the day before count from its closing price, as
 * brokers do for a day's profit.
 *
 * @param trades   how many orders filled, at least in part
 * @param position shares held now, negative when short
 * @param realized from shares that were closed today, against their average cost. Null if it cannot be worked out
 * @param open     from the shares held now. Null if it cannot be worked out
 * @param byBroker the day's profit or loss as the broker has it, to compare. Null if it gave none
 */
public record DayResult(String symbol, int trades, BigDecimal bought, BigDecimal sold, BigDecimal position, BigDecimal realized, BigDecimal open,
                        BigDecimal byBroker) {

    /** The day's profit or loss. Without trades, or if it cannot be worked out, the broker's own number. Null if there is none. */
    public BigDecimal best() {
        return trades > 0 && total() != null ? total() : byBroker;
    }

    private record Trade(boolean buy, BigDecimal shares, BigDecimal price, Instant at) {
    }

    /** Null if one of the two is. */
    public BigDecimal total() {
        return realized == null || open == null ? null : realized.add(open);
    }

    /**
     * @param orders  those for this stock
     * @param opening shares held before the first trade of the day
     * @param close   the closing price of the day before, or null if unknown. Only needed with opening shares
     * @param last    the price now, or null if unknown. Only needed with an open position
     */
    static DayResult of(String symbol, List<Entry> orders, LocalDate date, BigDecimal opening, BigDecimal close, BigDecimal last, BigDecimal byBroker) {
        List<Trade> trades = new ArrayList<>();
        int count = 0;
        boolean priced = opening.signum() == 0 || close != null;
        for (Entry e : orders) {
            List<Execution> today = e.executions().stream().filter(x -> x.at() == null || AccountDay.isOn(x.at(), date)).toList();
            today.forEach(x -> trades.add(new Trade(e.isBuy(), x.shares(), x.price(), x.at())));
            BigDecimal missing = missing(e);
            if (missing.signum() > 0) {
                trades.add(new Trade(e.isBuy(), missing, null, e.latest()));
                priced = false;
            }
            count += today.isEmpty() && missing.signum() == 0 ? 0 : 1;
        }
        trades.sort(Comparator.comparing(Trade::at, Comparator.nullsFirst(Comparator.naturalOrder())));

        BigDecimal position = opening;
        BigDecimal average = close == null ? BigDecimal.ZERO : close;
        BigDecimal realized = BigDecimal.ZERO;
        for (Trade t : trades) {
            BigDecimal change = t.buy ? t.shares : t.shares.negate();
            BigDecimal after = position.add(change);
            if (priced && position.signum() * change.signum() >= 0) {
                average = average.multiply(position.abs()).add(t.price.multiply(t.shares)).divide(after.abs(), 10, RoundingMode.HALF_UP);
            } else if (priced) {
                BigDecimal closed = t.shares.min(position.abs());
                BigDecimal each = position.signum() > 0 ? t.price.subtract(average) : average.subtract(t.price);
                realized = realized.add(each.multiply(closed));
                // What is left of a trade that went through zero is a new position.
                average = after.signum() == -position.signum() ? t.price : average;
            }
            position = after;
        }
        BigDecimal open = position.signum() == 0 ? BigDecimal.ZERO : last == null ? null : last.subtract(average).multiply(position);
        return new DayResult(symbol, count, shares(trades, true), shares(trades, false), position, priced ? realized : null, priced ? open : null,
                byBroker);
    }

    /** What the day's fills changed the position by. */
    static BigDecimal change(List<Entry> orders, LocalDate date) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Entry e : orders) {
            BigDecimal shares = e.executions().stream().filter(x -> x.at() == null || AccountDay.isOn(x.at(), date)).map(Execution::shares)
                    .reduce(missing(e), BigDecimal::add);
            sum = e.isBuy() ? sum.add(shares) : sum.subtract(shares);
        }
        return sum;
    }

    /** Filled shares for which the broker gave no price. */
    private static BigDecimal missing(Entry e) {
        return e.executions().stream().map(Execution::shares).reduce(e.filled(), BigDecimal::subtract).max(BigDecimal.ZERO);
    }

    private static BigDecimal shares(List<Trade> trades, boolean buy) {
        return trades.stream().filter(t -> t.buy == buy).map(Trade::shares).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
