package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.FeedInfo;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/** One day's session times. Nothing fills in the five minutes on either side of regular hours. */
public record TradingDay(Instant preOpen, Instant open, Instant close, Instant afterClose) {

    /** A day with no trading at all. */
    public static final TradingDay HOLIDAY = new TradingDay(Instant.MAX, Instant.MAX, Instant.MAX, Instant.MAX);
    private static final Duration GAP = Duration.ofMinutes(5);

    public static TradingDay standard(LocalDate date) {
        return of(date, LocalTime.of(16, 0), LocalTime.of(20, 0));
    }

    public static TradingDay of(LocalDate date, LocalTime close, LocalTime afterClose) {
        return new TradingDay(at(date, LocalTime.of(7, 0)), at(date, LocalTime.of(9, 30)), at(date, close), at(date, afterClose));
    }

    private static Instant at(LocalDate date, LocalTime time) {
        return date.atTime(time).atZone(FeedInfo.MARKET).toInstant();
    }

    public Session at(Instant now) {
        if (equals(HOLIDAY) || now.isBefore(preOpen) || !now.isBefore(afterClose)) {
            return Session.CLOSED;
        }
        if (now.isBefore(open.minus(GAP))) {
            return Session.PRE;
        }
        if (now.isBefore(open)) {
            return Session.GAP;
        }
        if (now.isBefore(close)) {
            return Session.REGULAR;
        }
        return now.isBefore(close.plus(GAP)) ? Session.GAP : Session.AFTER;
    }
}
