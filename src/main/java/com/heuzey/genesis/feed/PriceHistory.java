package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.List;

/** Candles from the past, oldest first. All calls block. */
public interface PriceHistory {

    /** What {@link #minutes} no longer reaches. */
    @FunctionalInterface
    interface Older {
        /**
         * The candles just before this moment, as many as the source gives at once. Empty if there are none left.
         *
         * @param size 1, 5, 15, 30 or 60 minutes. The candles can be smaller
         */
        List<Bar> older(String symbol, int size, Instant before) throws Exception;
    }

    /**
     * Up to now, pre-market and after hours included.
     *
     * @param size 1, 5, 15 or 30 minutes
     */
    List<Bar> minutes(String symbol, int size, Instant from) throws Exception;

    /** @param checked false if some candles can have wrong prices, because a second source could not be asked */
    record Read(List<Bar> bars, boolean checked) {
    }

    /** The same candles as {@link #minutes}, for who wants to ask again if they could not be checked. */
    default Read read(String symbol, int size, Instant from) throws Exception {
        return new Read(minutes(symbol, size, from), true);
    }

    Older older();

    /** One candle per trading day, from regular hours only and as far back as they go. It can leave out today. */
    List<Bar> days(String symbol) throws Exception;
}
