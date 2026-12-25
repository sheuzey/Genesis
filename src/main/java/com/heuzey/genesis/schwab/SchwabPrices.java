package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.PriceHistory;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/** Schwab's candles, from all exchanges. */
public final class SchwabPrices implements PriceHistory {

    private final SchwabRest rest;

    public SchwabPrices(SchwabRest rest) {
        this.rest = rest;
    }

    @Override
    public List<Bar> minutes(String symbol, int size, Instant from) throws IOException, InterruptedException {
        return SchwabMessages.candles(rest.minutePrices(symbol, size, from, Instant.now()));
    }

    @Override
    public List<Bar> days(String symbol) throws IOException, InterruptedException {
        return SchwabMessages.candles(rest.dailyPrices(symbol, "year", 2));
    }
}
