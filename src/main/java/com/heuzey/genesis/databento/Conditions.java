package com.heuzey.genesis.databento;

import java.util.Set;

/** What the exchanges say about a trade or quote, in Databento's numbers for the letters of the two official feeds. */
final class Conditions {

    /** Each trade with up to four. These are the ones that let it count as the last price. 0 is none. */
    private static final Set<Integer> SETS_LAST = Set.of(0, 1, 2, 4, 6, 7, 9, 13, 17, 21, 25, 26, 28, 30, 31);
    /** Reported late or out of order, so they can also come during a halt. */
    private static final Set<Integer> LATE = Set.of(10, 14, 18, 23, 27, 29);

    private Conditions() {
    }

    /** Whether it is the stock's last price now. Odd lots, average prices, late reports and official opening and closing prices are not. */
    static boolean setsLast(int conditions) {
        return all(conditions, SETS_LAST, true);
    }

    /** Whether the trade just happened, so that the stock does trade. */
    static boolean isNew(int conditions) {
        return all(conditions, LATE, false);
    }

    private static boolean all(int conditions, Set<Integer> set, boolean in) {
        for (int shift = 0; shift < 32; shift += 8) {
            if (set.contains(conditions >>> shift & 0xFF) != in) {
                return false;
            }
        }
        return true;
    }

    /** Whether orders can trade with the bid of a quote in this condition. */
    static boolean hasBid(long quote) {
        return quote != 10 && isOpen(quote);
    }

    static boolean hasAsk(long quote) {
        return quote != 11 && isOpen(quote);
    }

    /** Closed, closing, not firm, slow on both sides or halted ones do not count for the best quote of the market either. */
    private static boolean isOpen(long quote) {
        return quote <= 1 || quote == 4 || quote >= 6 && quote <= 11;
    }
}
