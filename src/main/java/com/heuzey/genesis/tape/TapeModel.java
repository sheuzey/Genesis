package com.heuzey.genesis.tape;

import com.heuzey.genesis.feed.FeedEvent;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Recent trades for one symbol, in arrival order. Each stays until {@link #forgetBefore} passes it,
 * and none is dropped sooner or merged. Used on one thread only.
 */
public final class TapeModel {

    /** Prices and sizes repeat a lot. This many different ones are shared between trades. */
    private static final int SHARED = 4096;

    /** A quote this much later than a trade does not change its color any more, in nanoseconds. */
    private static final long TOO_LATE = 1_000_000_000L;

    private final Ring<TapeRow> rows = new Ring<>();
    private final Map<BigDecimal, BigDecimal> shared = new HashMap<>();
    /** The rows that pass the filter. Empty while there is no filter. */
    private final Ring<TapeRow> shown = new Ring<>();
    private BigDecimal minimumSize = BigDecimal.ZERO;

    private final PastQuotes quotes = new PastQuotes();
    private FeedEvent.State state = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);
    private Instant lostAt;
    private long trades;
    private long forgotten;
    private long unmatched;

    public void apply(FeedEvent event) {
        switch (event) {
            case FeedEvent.Quote q -> quote(quotes.add(q.time(), share(q.bid()), share(q.ask())));
            case FeedEvent.Trade t -> trade(t);
            case FeedEvent.Correction c -> correct(c);
            case FeedEvent.Cancel c -> {
                TapeRow row = find(c.exchange(), c.id());
                if (row == null) {
                    unmatched++;
                } else {
                    row.cancelled = true;
                }
            }
            case FeedEvent.State s -> state(s);
            case FeedEvent.HaltChange h -> {
                // The ladder shows it.
            }
            case FeedEvent.Limits l -> {
                // The chart shows them.
            }
        }
    }

    private BigDecimal share(BigDecimal n) {
        if (n == null) {
            return null;
        }
        if (shared.size() >= SHARED) {
            shared.clear();
        }
        BigDecimal known = shared.putIfAbsent(n, n);
        return known == null ? n : known;
    }

    /**
     * The newest trade with this id, or null. It looks through them all, which takes about a millisecond.
     * Corrections and cancels are rare, and an index of every id would take as much memory as the trades.
     */
    private TapeRow find(String exchange, long id) {
        for (int i = rows.size() - 1; i >= 0; i--) {
            TapeRow row = rows.get(i);
            if (row.id == id && !row.isGap() && Objects.equals(row.exchange, exchange)) {
                return row;
            }
        }
        return null;
    }

    /** The trades that came before a quote, but happened after it, met this one. */
    private void quote(PastQuotes.Quote quote) {
        if (quote == null || quote.since() == Long.MIN_VALUE) {
            return;
        }
        for (int i = rows.size() - 1; i >= 0; i--) {
            TapeRow row = rows.get(i);
            // Almost always at the first one.
            if (row.isGap() || row.newest <= quote.since() || row.receivedBefore(rows.get(rows.size() - 1).received() - TOO_LATE)) {
                return;
            }
            if (row.time > quote.since()) {
                row.met(quote);
            }
        }
    }

    private void trade(FeedEvent.Trade t) {
        TapeRow row = new TapeRow(t.time(), t.arrival().wall(), t.exchange() == null ? null : t.exchange().intern(), t.id(),
                share(t.price()), share(t.size()), rows.size() == 0 ? null : rows.get(rows.size() - 1));
        row.met(quotes.before(row.time));
        trades++;
        append(row);
    }

    private void correct(FeedEvent.Correction c) {
        TapeRow row = find(c.exchange(), c.originalId());
        if (row == null) {
            unmatched++;
            return;
        }
        boolean before = passes(row);
        row.id = c.newId();
        row.price = share(c.price());
        row.size = share(c.size());
        row.color();
        if (filtering() && before != passes(row)) {
            refilter();
        }
    }

    private void state(FeedEvent.State s) {
        if (state.status() == FeedEvent.Status.LIVE && s.status() != FeedEvent.Status.LIVE) {
            lostAt = s.at();
        } else if (s.status() == FeedEvent.Status.LIVE) {
            if (lostAt != null) {
                append(new TapeRow(lostAt, s.at()));
                lostAt = null;
            }
            if (state.status() != FeedEvent.Status.LIVE) {
                // A quote from before the break must not color trades after it.
                quotes.clear();
            }
        }
        state = s;
    }

    private void append(TapeRow row) {
        rows.add(row);
        if (filtering() && passes(row)) {
            shown.add(row);
        }
    }

    private boolean filtering() {
        return minimumSize.signum() > 0;
    }

    private boolean passes(TapeRow row) {
        return row.isGap() || row.size.compareTo(minimumSize) >= 0;
    }

    private void refilter() {
        shown.clear();
        for (int i = 0; filtering() && i < rows.size(); i++) {
            if (passes(rows.get(i))) {
                shown.add(rows.get(i));
            }
        }
    }

    /** Hides smaller trades from view. They stay in memory and come back when this is lowered. */
    public void setMinimumSize(BigDecimal size) {
        minimumSize = size;
        refilter();
    }

    /**
     * Drops rows received before the cutoff, so memory use stays level all day.
     *
     * @return how many of them were passing the filter
     */
    public int forgetBefore(Instant cutoff) {
        int before = size();
        long limit = TapeRow.nanos(cutoff);
        while (rows.size() > 0 && rows.get(0).receivedBefore(limit)) {
            TapeRow row = rows.removeOldest();
            if (shown.size() > 0 && shown.get(0) == row) {
                shown.removeOldest();
            }
            if (!row.isGap()) {
                forgotten++;
            }
        }
        return before - size();
    }

    /** Number of rows that pass the filter. */
    public int size() {
        return filtering() ? shown.size() : rows.size();
    }

    public TapeRow row(int index) {
        return filtering() ? shown.get(index) : rows.get(index);
    }

    /** All trades seen since this symbol was loaded, including forgotten ones. */
    public long trades() {
        return trades;
    }

    /** Trades still in memory, filtered or not. */
    public long kept() {
        return trades - forgotten;
    }

    /** Corrections and cancels for trades that are not in memory: forgotten, or from before this symbol was loaded. */
    public long unmatched() {
        return unmatched;
    }

    public FeedEvent.State state() {
        return state;
    }
}
