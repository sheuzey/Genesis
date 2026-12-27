package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * How many shares of each stock there were before the day's first trade: the position now, less what was traded. The orders
 * and the positions are read one after the other, so for a moment one can know of a fill and the other not. The number
 * is the same all day, so another one only counts after it has stayed for a while.
 */
final class Openings {

    private static final long PATIENCE = Duration.ofSeconds(10).toNanos();

    private record Doubt(BigDecimal shares, long since) {
    }

    private final Map<String, BigDecimal> known = new HashMap<>();
    private final Map<String, Doubt> doubts = new HashMap<>();
    private LocalDate date;

    BigDecimal of(String symbol) {
        return known.getOrDefault(symbol, BigDecimal.ZERO);
    }

    void read(AccountDay day) {
        boolean first = !day.date().equals(date);
        if (first) {
            date = day.date();
            known.clear();
            doubts.clear();
        }
        Map<String, List<Entry>> orders = day.orders().stream().collect(Collectors.groupingBy(Entry::symbol));
        Set<String> symbols = new HashSet<>(known.keySet());
        symbols.addAll(orders.keySet());
        symbols.addAll(day.positions().keySet());
        for (String s : symbols) {
            BigDecimal held = day.positions().containsKey(s) ? day.positions().get(s).shares() : BigDecimal.ZERO;
            BigDecimal found = held.subtract(DayResult.change(orders.getOrDefault(s, List.of()), date));
            Doubt doubt = doubts.get(s);
            if (first || doubt != null && doubt.shares.compareTo(found) == 0 && day.asOf() - doubt.since >= PATIENCE) {
                known.put(s, found);
                doubts.remove(s);
            } else if (found.compareTo(of(s)) == 0) {
                doubts.remove(s);
            } else if (doubt == null || doubt.shares.compareTo(found) != 0) {
                doubts.put(s, new Doubt(found, day.asOf()));
            }
        }
    }
}
