package com.heuzey.genesis.schwab;

import com.heuzey.genesis.orders.TradingDay;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.heuzey.genesis.feed.FeedInfo;

/** Today's session times from Schwab, so holidays and early closes are right. Read once a day in the background. */
public final class SchwabHours implements Function<LocalDate, TradingDay>, AutoCloseable {

    private record Known(LocalDate date, TradingDay day) {
    }

    private final SchwabRest rest;
    private final Clock clock;
    private final ScheduledExecutorService reader = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("market-hours").factory());
    private volatile Known known;
    /** Only a new login can help, so stop asking until {@link #refresh}. */
    private volatile boolean needsLogin;

    public SchwabHours(SchwabRest rest, Clock clock) {
        this.rest = rest;
        this.clock = clock;
        reader.scheduleWithFixedDelay(() -> {
            if (!needsLogin) {
                read();
            }
        }, 0, 30, TimeUnit.SECONDS);
    }

    public void refresh() {
        needsLogin = false;
        if (!reader.isShutdown()) {
            reader.execute(this::read);
        }
    }

    @Override
    public TradingDay apply(LocalDate date) {
        Known k = known;
        return k != null && k.date.equals(date) ? k.day : null;
    }

    private void read() {
        LocalDate today = clock.instant().atZone(FeedInfo.MARKET).toLocalDate();
        if (apply(today) != null) {
            return;
        }
        try {
            TradingDay day = parse(rest.equityHours(), today);
            if (day != null) {
                known = new Known(today, day);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            needsLogin = e instanceof SchwabAuth.LoginRequired;
        }
    }

    /** VERIFY the format against live data. Returns null if the answer is not clearly about this date. */
    static TradingDay parse(JsonNode answer, LocalDate date) {
        for (JsonNode product : answer.path("equity")) {
            if (!product.path("date").asString("").equals(date.toString())) {
                continue;
            }
            if (product.path("isOpen").isBoolean() && !product.path("isOpen").asBoolean()) {
                return TradingDay.HOLIDAY;
            }
            JsonNode hours = product.path("sessionHours");
            Instant open = time(hours, "regularMarket", "start");
            Instant close = time(hours, "regularMarket", "end");
            Instant pre = time(hours, "preMarket", "start");
            Instant after = time(hours, "postMarket", "end");
            if (open != null && close != null) {
                return new TradingDay(pre == null ? open.minus(Duration.ofMinutes(5)) : pre, open, close,
                        after == null ? close.plus(Duration.ofMinutes(5)) : after);
            }
        }
        return null;
    }

    private static Instant time(JsonNode hours, String session, String end) {
        String text = hours.path(session).path(0).path(end).asString("");
        return text.isEmpty() ? null : OffsetDateTime.parse(text).toInstant();
    }

    @Override
    public void close() {
        reader.shutdownNow();
    }
}
