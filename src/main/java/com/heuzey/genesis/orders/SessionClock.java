package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.FeedInfo;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.function.Function;

/** Tells which session it is, always in US Eastern time. */
public final class SessionClock {

    private final Clock clock;
    private final Function<LocalDate, TradingDay> days;

    /** @param days gives a date's sessions, or null while they are not known */
    public SessionClock(Clock clock, Function<LocalDate, TradingDay> days) {
        this.clock = clock;
        this.days = days;
    }

    /** Normal hours every weekday. It knows no holidays, so it is for simulated markets only. */
    public static SessionClock weekdays(Clock clock) {
        return new SessionClock(clock, date -> FeedInfo.isWeekend(date)
                ? TradingDay.HOLIDAY : TradingDay.standard(date));
    }

    public Instant now() {
        return clock.instant();
    }

    /** How far this is ahead of the real time, in whole seconds. Only the made-up market has a clock that can start at another time. */
    public long ahead() {
        return Math.round(Duration.between(Instant.now(), now()).toMillis() / 1_000.0);
    }

    public Session session() {
        TradingDay day = today();
        return day == null ? Session.UNKNOWN : day.at(now());
    }

    /** Time left in regular hours, or null outside them. */
    public Duration untilClose() {
        return session() == Session.REGULAR ? Duration.between(now(), today().close()) : null;
    }

    private TradingDay today() {
        return days.apply(now().atZone(FeedInfo.MARKET).toLocalDate());
    }
}
