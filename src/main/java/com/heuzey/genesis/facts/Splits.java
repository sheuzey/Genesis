package com.heuzey.genesis.facts;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * The reverse splits of a stock that are known, also one that is announced. Which of them has happened depends on the day,
 * and a new one may be announced soon after the last.
 *
 * @param all never empty. The newest first
 */
public record Splits(List<Split> all) {

    public Splits {
        all = all.stream().sorted(Comparator.comparing(Split::date).reversed()).toList();
    }

    /** The next one that is announced, or null. */
    public Split next(LocalDate today) {
        return all.stream().filter(s -> s.date().isAfter(today)).reduce((later, sooner) -> sooner).orElse(null);
    }

    /** The last one that took effect, or null. */
    public Split last(LocalDate today) {
        return all.stream().filter(s -> !s.date().isAfter(today)).findFirst().orElse(null);
    }

    /** The newest one that took effect after the one day and up to the other, or null. So numbers of these two days do not fit together. */
    public Split between(LocalDate earlier, LocalDate later) {
        Split last = last(later);
        return last != null && last.date().isAfter(earlier) ? last : null;
    }
}
