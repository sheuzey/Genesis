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
    /** Weekdays, so 30 years. */
    private static final int OLDER_DAYS = 7_800;
    /** How much further back the older candles go, in seconds: two years. */
    static final long OLDEST_MINUTES = 2 * 365 * 86_400L;

    /** How many trades stand for a minute. */
    private static final int PARTS = 12;

    private MadeUpHistory() {
    }

    /** One-minute candles between 4 AM and 8 PM on weekdays, up to a time and a price. The same for a symbol every time. */
    static List<Bar> minutes(String symbol, long until, long price) {
        long end = until / 60 * 60;
        // More than there can be in that time, with 960 a day.
        List<Bar> all = candles(new Random(symbol.hashCode()), end, price, 1, DAYS * 960);
        return all.stream().filter(b -> b.time() >= end - DAYS * 86_400L).toList();
    }

    /** @param size in minutes */
    static List<Bar> candles(Random random, long before, long price, int size, int count) {
        List<Bar> result = new ArrayList<>(count);
        double busier = Math.sqrt(size);
        for (long time = before - size * 60L; result.size() < count; time -= size * 60L) {
            ZonedDateTime t = Instant.ofEpochSecond(time).atZone(FeedInfo.MARKET);
            int minute = t.getHour() * 60 + t.getMinute();
            if (FeedInfo.isWeekend(t.toLocalDate()) || minute < 4 * 60 || minute >= 20 * 60) {
                continue;
            }
            boolean regular = MarketHours.isRegular(time);
            Bar bar = before(random, time, price, (int) ((regular ? 900 : 300) * busier), (regular ? 20_000_000 : 4_000_000) * size);
            result.add(bar);
            price = bar.open();
        }
        Collections.reverse(result);
        return result;
    }

    /** Trades that fit these candles, newest first: each goes from its open to one end, the other end and its close. */
    static List<Print> trades(List<Bar> minutes, long from, long to) {
        List<Print> result = new ArrayList<>();
        for (Bar b : minutes) {
            boolean rises = b.close() >= b.open();
            long[] corners = {b.open(), rises ? b.low() : b.high(), rises ? b.high() : b.low(), b.close()};
            for (int i = 0; i < PARTS; i++) {
                long time = b.time() + i * 60 / PARTS;
                if (time >= from && time < to) {
                    double along = i * 3.0 / (PARTS - 1);
                    int corner = Math.min(2, (int) along);
                    long price = cent(corners[corner] + (corners[corner + 1] - corners[corner]) * (along - corner));
                    result.add(new Print(time * 1_000_000_000L, price, Math.max(1, b.volume() / PARTS), true, true));
                }
            }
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
        while (result.size() < OLDER_DAYS) {
            day = day.minusDays(1);
            if (!FeedInfo.isWeekend(day)) {
                Bar bar = before(random, day.atStartOfDay(FeedInfo.MARKET).toEpochSecond(), price, (int) (price * 0.015), 2_000_000_000);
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
