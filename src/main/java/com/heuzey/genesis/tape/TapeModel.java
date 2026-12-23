package com.heuzey.genesis.tape;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Recent trades for one symbol, in arrival order. Each stays until {@link #forgetBefore} passes it,
 * and none is dropped sooner or merged. Used on one thread only.
 */
public final class TapeModel {

    /** Prices and sizes repeat a lot. This many different ones are shared between trades. */
    private static final int SHARED = 4096;

    private static final LocalTime REGULAR_OPEN = LocalTime.of(9, 30);
    private static final LocalTime REGULAR_CLOSE = LocalTime.of(16, 0);
    /** Official and corrected closing prints. They arrive just after 4:00 PM but belong to regular hours. */
    private static final Set<String> CLOSING_PRINTS = Set.of("6", "9", "M");

    private final RowRing rows = new RowRing();
    private final Map<BigDecimal, BigDecimal> shared = new HashMap<>();
    /** The rows that pass the filter. Empty while there is no filter. */
    private final RowRing shown = new RowRing();
    private BigDecimal minimumSize = BigDecimal.ZERO;

    private BigDecimal bid;
    private BigDecimal ask;
    private FeedEvent.State state = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);
    private Instant lostAt;
    private long trades;
    private long forgotten;
    private long unmatched;

    public void apply(FeedEvent event) {
        switch (event) {
            case FeedEvent.Quote q -> {
                bid = share(q.bid());
                ask = share(q.ask());
            }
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

    private void trade(FeedEvent.Trade t) {
        TapeRow row = new TapeRow(t.time(), t.arrival().wall(), t.exchange() == null ? null : t.exchange().intern(), t.id(),
                share(t.price()), share(t.size()), bid, ask);
        row.side = side(row);
        row.extended = isExtended(t.time(), t.conditions());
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
        row.side = side(row);
        row.extended = isExtended(row.time(), c.conditions());
        row.corrected = true;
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
                bid = null;
                ask = null;
            }
        }
        state = s;
    }

    private static TapeRow.Side side(TapeRow row) {
        if (row.ask != null && row.price.compareTo(row.ask) >= 0) {
            return TapeRow.Side.BUY;
        }
        if (row.bid != null && row.price.compareTo(row.bid) <= 0) {
            return TapeRow.Side.SELL;
        }
        return TapeRow.Side.NEUTRAL;
    }

    /** Conditions T and U mean extended hours. The clock covers feeds that leave them out. */
    static boolean isExtended(Instant time, Set<String> conditions) {
        if (conditions.contains("T") || conditions.contains("U")) {
            return true;
        }
        if (conditions.stream().anyMatch(CLOSING_PRINTS::contains)) {
            return false;
        }
        LocalTime t = time.atZone(FeedInfo.MARKET).toLocalTime();
        return t.isBefore(REGULAR_OPEN) || !t.isBefore(REGULAR_CLOSE);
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
