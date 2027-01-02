package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.CheckedPrices;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Print;
import com.heuzey.genesis.feed.Px;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Candles from all exchanges since 2016, pre-market and after hours included, and adjusted for splits like Schwab's.
 * The free plan has them too, except for the last 15 minutes.
 */
public final class AlpacaPrices implements PriceHistory.Older, CheckedPrices.Check {

    /** The most that Alpaca sends at once. */
    private static final int MOST = 10_000;
    private static final long TEN_SECONDS = 10_000_000_000L;

    private final AlpacaRest rest;

    public AlpacaPrices(AlpacaRest rest) {
        this.rest = rest;
    }

    @Override
    public List<Bar> older(String symbol, int size, Instant before) throws IOException, InterruptedException {
        // The end counts too.
        List<Bar> result = new ArrayList<>();
        read(symbol, size, "2016-01-01&end=" + before.minusSeconds(1), "older prices", result);
        Collections.reverse(result);
        return result;
    }

    /** Needs a plan with all exchanges in real time. */
    @Override
    public List<Bar> since(String symbol, int size, Instant from) throws IOException, InterruptedException {
        List<Bar> result = new ArrayList<>();
        String next = "";
        do {
            next = read(symbol, size, from + (next.isEmpty() ? "" : "&page_token=" + URLEncoder.encode(next, StandardCharsets.UTF_8)), "prices", result);
        } while (!next.isEmpty());
        return result;
    }

    /**
     * Adds one page, newest first.
     *
     * @param start where to begin, and more of the request
     * @return what to ask for to get the next page, or an empty text after the last one
     */
    private String read(String symbol, int size, String start, String name, List<Bar> result) throws IOException, InterruptedException {
        JsonNode answer = rest.get("/v2/stocks/bars?symbols=" + AlpacaRest.symbol(symbol) + "&timeframe=" + (size == 60 ? "1Hour" : size + "Min")
                + "&start=" + start + "&limit=" + MOST + "&adjustment=split&feed=sip&sort=desc", name);
        for (JsonNode ofSymbol : answer.path("bars")) {
            for (JsonNode b : ofSymbol) {
                Bar bar = bar(b);
                if (bar != null) {
                    result.add(bar);
                }
            }
        }
        return answer.path("next_page_token").asString("");
    }

    /** Needs that plan too, for the last 15 minutes. */
    @Override
    public PriceHistory.Trades trades(String symbol, Instant from, Instant to) throws IOException, InterruptedException {
        List<Print> result = new ArrayList<>();
        String next = "";
        do {
            // The end counts too.
            JsonNode answer = rest.get("/v2/stocks/trades?symbols=" + AlpacaRest.symbol(symbol) + "&start=" + from + "&end=" + to.minusNanos(1) + "&limit=" + MOST
                    + "&feed=sip&sort=desc" + (next.isEmpty() ? "" : "&page_token=" + URLEncoder.encode(next, StandardCharsets.UTF_8)), "trades");
            for (JsonNode ofSymbol : answer.path("trades")) {
                for (JsonNode t : ofSymbol) {
                    // Those that were taken back or corrected later are still in the list.
                    String changed = t.path("u").asString("");
                    if (!changed.equals("canceled") && !changed.equals("incorrect")) {
                        Instant at = Instant.parse(t.path("t").asString());
                        result.add(new Print(at.getEpochSecond() * 1_000_000_000L + at.getNano(), price(t, "p"), t.path("s").asLong(0), AlpacaMessages.setsLast(t), AlpacaMessages.atMarket(t)));
                    }
                }
            }
            next = answer.path("next_page_token").asString("");
        } while (!next.isEmpty() && (result.isEmpty() || result.getFirst().nanos() - result.getLast().nanos() < TEN_SECONDS));
        return new PriceHistory.Trades(result, next.isEmpty());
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
