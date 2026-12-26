package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Candles from all exchanges since 2016, pre-market and after hours included, and adjusted for splits like Schwab's.
 * The free plan has them too, except for the last 15 minutes.
 */
public final class AlpacaPrices implements PriceHistory.Older {

    /** The most that Alpaca sends at once. */
    private static final int MOST = 10_000;

    private final AlpacaRest rest;

    public AlpacaPrices(AlpacaRest rest) {
        this.rest = rest;
    }

    @Override
    public List<Bar> older(String symbol, int size, Instant before) throws IOException, InterruptedException {
        // The end counts too.
        JsonNode answer = rest.get("/v2/stocks/bars?symbols=" + AlpacaRest.symbol(symbol) + "&timeframe=" + (size == 60 ? "1Hour" : size + "Min")
                + "&start=2016-01-01&end=" + before.minusSeconds(1) + "&limit=" + MOST + "&adjustment=split&feed=sip&sort=desc", "older prices");
        List<Bar> result = new ArrayList<>();
        for (JsonNode ofSymbol : answer.path("bars")) {
            for (JsonNode b : ofSymbol) {
                Bar bar = bar(b);
                if (bar != null) {
                    result.add(bar);
                }
            }
        }
        Collections.reverse(result);
        return result;
    }

    /** Null if it makes no sense. */
    private static Bar bar(JsonNode b) {
        long open = price(b, "o");
        long high = price(b, "h");
        long low = price(b, "l");
        long close = price(b, "c");
        long volume = b.path("v").asLong(0);
        if (low <= 0 || low > Math.min(open, close) || high < Math.max(open, close) || volume < 0) {
            return null;
        }
        long time = Instant.parse(b.path("t").asString()).getEpochSecond();
        // Its own average price of the candle is better than the middle.
        double average = b.path("vw").asDouble(0);
        return average <= 0 ? Bar.of(time, open, high, low, close, volume)
                : new Bar(time, open, high, low, close, volume, Math.round(average * Px.DOLLAR * volume));
    }

    private static long price(JsonNode b, String field) {
        JsonNode n = b.path(field);
        return n.isNumber() ? Px.of(n.decimalValue()) : 0;
    }
}
