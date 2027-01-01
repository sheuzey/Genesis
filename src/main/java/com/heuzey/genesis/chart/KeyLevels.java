package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.MarketHours;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static com.heuzey.genesis.feed.FeedInfo.MARKET;

/**
 * Prices of today and the trading day before that many traders watch: a stock often turns there, or runs once it is past one.
 * In {@link com.heuzey.genesis.feed.Px} units, and 0 while they are not known.
 *
 * @param preHigh     the highest price of pre-market, from 4 AM until the opening
 * @param dayHigh     the highest price of today's regular hours
 * @param highBefore  of the regular hours of the day before, like the other two
 * @param closeBefore what the change in percent counts from
 */
public record KeyLevels(long preHigh, long preLow, long dayHigh, long highBefore, long lowBefore, long closeBefore) {

    public static final KeyLevels NONE = new KeyLevels(0, 0, 0, 0, 0, 0);
    /** Trades in the night are few and often far from the market. */
    private static final LocalTime PRE_MARKET = LocalTime.of(4, 0);

    /** One of them with its short name. */
    public record Level(String name, long price) {
    }

    /**
     * @param today  the minutes of today
     * @param before the days before today, oldest first
     */
    static KeyLevels of(LocalDate day, Collection<Bar> today, List<Bar> before) {
        long preHigh = 0;
        long preLow = 0;
        long dayHigh = 0;
        if (!MarketHours.isClosed(day)) {
            long first = day.atTime(PRE_MARKET).atZone(MARKET).toEpochSecond();
            long open = MarketHours.open(day);
            long close = MarketHours.close(day);
            for (Bar b : today) {
                if (b.time() >= first && b.time() < open) {
                    preHigh = Math.max(preHigh, b.high());
                    preLow = preLow == 0 ? b.low() : Math.min(preLow, b.low());
                } else if (b.time() >= open && b.time() < close) {
                    dayHigh = Math.max(dayHigh, b.high());
                }
            }
        }
        Bar last = before == null || before.isEmpty() ? null : before.getLast();
        return new KeyLevels(preHigh, preLow, dayHigh, last == null ? 0 : last.high(), last == null ? 0 : last.low(), last == null ? 0 : last.close());
    }

    /** Those that are known. */
    public List<Level> all() {
        List<Level> levels = new ArrayList<>();
        for (Level l : new Level[]{new Level("PM HIGH", preHigh), new Level("PM LOW", preLow), new Level("DAY HIGH", dayHigh),
                new Level("PREV HIGH", highBefore), new Level("PREV LOW", lowBefore), new Level("PREV CLOSE", closeBefore)}) {
            if (l.price > 0) {
                levels.add(l);
            }
        }
        return levels;
    }
}
