package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.PriceHistory;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Schwab's candles, from all exchanges. Its days go back to the listing or the 1980s, but its minutes only some weeks
 * (1 minute) or nine months (the others). So older minutes come from another source.
 */
public final class SchwabPrices implements PriceHistory {

    /** Before anything that Schwab has. */
    private static final Instant BEGINNING = Instant.parse("1971-01-01T05:00:00Z");

    private final SchwabRest rest;
    private final Older older;

    public SchwabPrices(SchwabRest rest, Older older) {
        this.rest = rest;
        this.older = older;
    }

    @Override
    public List<Bar> minutes(String symbol, int size, Instant from) throws IOException, InterruptedException {
        return SchwabMessages.candles(rest.minutePrices(symbol, size, from, Instant.now()));
    }

    @Override
    public Older older() {
        return older;
    }

    @Override
    public List<Bar> days(String symbol) throws IOException, InterruptedException {
        return SchwabMessages.candles(rest.dailyPrices(symbol, BEGINNING, Instant.now()));
    }
}
