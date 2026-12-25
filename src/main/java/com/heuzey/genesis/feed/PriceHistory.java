package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.List;

/** Candles from the past, oldest first. Both calls block. */
public interface PriceHistory {

    /**
     * Up to now, pre-market and after hours included.
     *
     * @param size 1, 5, 15 or 30 minutes
     */
    List<Bar> minutes(String symbol, int size, Instant from) throws Exception;

    /** One candle per trading day, from regular hours only. It can leave out today. */
    List<Bar> days(String symbol) throws Exception;
}
