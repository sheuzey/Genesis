package com.heuzey.genesis.feed;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Candles for the replay market, about as busy as its live trades. They are made from the newest to the oldest, so that they end at a given price. */
final class MadeUpHistory {

    private static final int DAYS = 60;
    private static final int OLDER_DAYS = 400;

    private MadeUpHistory() {
    }

    /** One-minute candles between 4 AM and 8 PM on weekdays, up to a time and a price. The same for a symbol every time. */
    static List<Bar> minutes(String symbol, long until, long price) {
        Random random = new Random(symbol.hashCode());
        List<Bar> result = new ArrayList<>();
        long newest = until / 60 * 60 - 60;
        for (long time = newest; time > newest - DAYS * 86_400L; time -= 60) {
            ZonedDateTime t = Instant.ofEpochSecond(time).atZone(FeedInfo.MARKET);
            int minute = t.getHour() * 60 + t.getMinute();
            if (FeedInfo.isWeekend(t.toLocalDate()) || minute < 4 * 60 || minute >= 20 * 60) {
                continue;
            }
            boolean regular = minute >= 570 && minute < 960;
            Bar bar = before(random, time, price, regular ? 900 : 300, regular ? 20_000_000 : 4_000_000);
            result.add(bar);
            price = bar.open();
        }
        Collections.reverse(result);
        return result;
    }

    /** One candle for each weekday before this one. */
    static List<Bar> days(Bar next) {
        Random random = new Random(next.open());
        List<Bar> result = new ArrayList<>();
        LocalDate day = Instant.ofEpochSecond(next.time()).atZone(FeedInfo.MARKET).toLocalDate();
        long price = next.open();
        for (int i = 0; i < OLDER_DAYS; i++) {
            day = day.minusDays(1);
            if (!FeedInfo.isWeekend(day)) {
                Bar bar = before(random, day.atStartOfDay(FeedInfo.MARKET).toEpochSecond(), price, 15_000, 2_000_000_000);
                result.add(bar);
                price = bar.open();
            }
        }
        Collections.reverse(result);
        return result;
    }

    /** @param step how far prices go in one candle, in {@link Px} units */
    private static Bar before(Random random, long time, long close, int step, int shares) {
        long open = Math.max(Px.DOLLAR, cent(close + random.nextGaussian() * step));
        long high = cent(Math.max(open, close) + Math.abs(random.nextGaussian()) * step / 2);
        long low = Math.max(Px.DOLLAR / 2, cent(Math.min(open, close) - Math.abs(random.nextGaussian()) * step / 2));
        return Bar.of(time, open, high, low, close, (long) (shares * (0.3 + random.nextDouble() * 1.4)));
    }

    private static long cent(double price) {
        return Math.round(price / 100) * 100;
    }
}
