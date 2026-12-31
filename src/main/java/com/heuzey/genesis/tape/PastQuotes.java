package com.heuzey.genesis.tape;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * The best bid and ask of the last seconds, to find those that a trade met. Trades and quotes come in separate lines from the
 * exchanges, so a newer quote is often here before the trade that caused it. Some trades are reported seconds late.
 */
final class PastQuotes {

    /** How far back a trade can be looked up, in nanoseconds. Trades outside the exchanges are reported up to 10 seconds late. */
    static final long KEPT = 15_000_000_000L;

    /** @param since when it began to count, on the exchanges' clock */
    record Quote(long since, BigDecimal bid, BigDecimal ask) {
    }

    private static final Quote UNKNOWN = new Quote(Long.MIN_VALUE, null, null);

    /** In the order they came. Each counts until the next one. */
    private final Ring<Quote> quotes = new Ring<>();

    /**
     * @param time null for one that counts for every trade that comes after it
     * @return null if the prices are the same as before
     */
    Quote add(Instant time, BigDecimal bid, BigDecimal ask) {
        if (time == null) {
            quotes.clear();
        }
        Quote last = quotes.size() == 0 ? UNKNOWN : quotes.get(quotes.size() - 1);
        if (quotes.size() > 0 && Objects.equals(last.bid, bid) && Objects.equals(last.ask, ask)) {
            return null;
        }
        // Each exchange has its own clock, so a newer quote can have an older time. The order they came in is right.
        Quote quote = new Quote(time == null ? Long.MIN_VALUE : Math.max(last.since, TapeRow.nanos(time)), bid, ask);
        quotes.add(quote);
        // The oldest one kept is the one that counted at that moment, however old it is.
        while (quotes.size() > 1 && quotes.get(1).since < quote.since - KEPT) {
            quotes.removeOldest();
        }
        return quote;
    }

    /**
     * The last one from before a moment. One from the same moment does not count: it shows what the trade left behind.
     * Without prices if that is not known.
     */
    Quote before(long time) {
        int from = 0;
        int to = quotes.size();
        while (from < to) {
            int middle = (from + to) >>> 1;
            if (quotes.get(middle).since < time) {
                from = middle + 1;
            } else {
                to = middle;
            }
        }
        return from == 0 ? UNKNOWN : quotes.get(from - 1);
    }

    void clear() {
        quotes.clear();
    }
}
