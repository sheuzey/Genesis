package com.heuzey.genesis.tape;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Every trade for one symbol, in arrival order. Never drops or merges one. Used on one thread only. */
public final class TapeModel {

    private record Key(String exchange, long id) {
    }

    private static final LocalTime REGULAR_OPEN = LocalTime.of(9, 30);
    private static final LocalTime REGULAR_CLOSE = LocalTime.of(16, 0);
    /** Official and corrected closing prints. They arrive just after 4:00 PM but belong to regular hours. */
    private static final Set<String> CLOSING_PRINTS = Set.of("6", "9", "M");

    private final List<TapeRow> rows = new ArrayList<>();
    private final Map<Key, TapeRow> byId = new HashMap<>();
    /** Positions in {@link #rows} that pass the filter. Unused while there is no filter. */
    private int[] shown = new int[256];
    private int shownCount;
    private BigDecimal minimumSize = BigDecimal.ZERO;

    private BigDecimal bid;
    private BigDecimal ask;
    private FeedEvent.State state = new FeedEvent.State(FeedEvent.Status.CONNECTING, "", Instant.EPOCH);
    private Instant lostAt;
    private long trades;
    private long unmatched;

    public void apply(FeedEvent event) {
        switch (event) {
            case FeedEvent.Quote q -> {
                bid = q.bid();
                ask = q.ask();
            }
            case FeedEvent.Trade t -> trade(t);
            case FeedEvent.Correction c -> correct(c);
            case FeedEvent.Cancel c -> {
                TapeRow row = byId.get(new Key(c.exchange(), c.id()));
                if (row == null) {
                    unmatched++;
                } else {
                    row.cancelled = true;
                }
            }
            case FeedEvent.State s -> state(s);
        }
    }

    private void trade(FeedEvent.Trade t) {
        TapeRow row = new TapeRow(t.time(), t.exchange(), t.price(), t.size(), bid, ask);
        row.side = side(row);
        row.extended = isExtended(t.time(), t.conditions());
        byId.put(new Key(t.exchange(), t.id()), row);
        trades++;
        append(row);
    }

    private void correct(FeedEvent.Correction c) {
        TapeRow row = byId.remove(new Key(c.exchange(), c.originalId()));
        if (row == null) {
            unmatched++;
            return;
        }
        byId.put(new Key(c.exchange(), c.newId()), row);
        boolean before = passes(row);
        row.price = c.price();
        row.size = c.size();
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
            show(rows.size() - 1);
        }
    }

    private boolean filtering() {
        return minimumSize.signum() > 0;
    }

    private boolean passes(TapeRow row) {
        return row.isGap() || row.size.compareTo(minimumSize) >= 0;
    }

    private void show(int index) {
        if (shownCount == shown.length) {
            shown = Arrays.copyOf(shown, shownCount * 2);
        }
        shown[shownCount++] = index;
    }

    private void refilter() {
        shownCount = 0;
        for (int i = 0; filtering() && i < rows.size(); i++) {
            if (passes(rows.get(i))) {
                show(i);
            }
        }
    }

    /** Hides smaller trades from view. They stay in memory and come back when this is lowered. */
    public void setMinimumSize(BigDecimal size) {
        minimumSize = size;
        refilter();
    }

    /** Number of rows that pass the filter. */
    public int size() {
        return filtering() ? shownCount : rows.size();
    }

    public TapeRow row(int index) {
        return rows.get(filtering() ? shown[index] : index);
    }

    /** All trades kept, filtered or not. */
    public long trades() {
        return trades;
    }

    /** Corrections and cancels for trades from before this symbol was loaded. */
    public long unmatched() {
        return unmatched;
    }

    public FeedEvent.State state() {
        return state;
    }
}
