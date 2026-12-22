package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.TradingDay;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

class SchwabHoursTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 24);

    @Test
    void readsAnEarlyClose() {
        assertEquals(TradingDay.of(DATE, LocalTime.of(13, 0), LocalTime.of(17, 0)), SchwabHours.parse(Json.MAPPER.readTree("""
                {"equity":{"EQ":{"date":"2026-12-24","isOpen":true,"sessionHours":{
                  "preMarket":[{"start":"2026-12-24T07:00:00-05:00","end":"2026-12-24T09:30:00-05:00"}],
                  "regularMarket":[{"start":"2026-12-24T09:30:00-05:00","end":"2026-12-24T13:00:00-05:00"}],
                  "postMarket":[{"start":"2026-12-24T13:00:00-05:00","end":"2026-12-24T17:00:00-05:00"}]}}}}"""), DATE));
    }

    @Test
    void readsAHolidayAndIgnoresOtherDates() {
        String closed = "{\"equity\":{\"equity\":{\"date\":\"2026-12-25\",\"isOpen\":false}}}";
        assertEquals(TradingDay.HOLIDAY, SchwabHours.parse(Json.MAPPER.readTree(closed), DATE.plusDays(1)));
        assertNull(SchwabHours.parse(Json.MAPPER.readTree(closed), DATE));
        assertNull(SchwabHours.parse(Json.MAPPER.readTree("{}"), DATE));
    }

    @Test
    void borrowFieldsMergeAndUnknownStaysUnknown() {
        SchwabMessages.TopMerger m = new SchwabMessages.TopMerger();
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"3\":95,\"11\":0,\"12\":100}"), Arrival.now());
        assertEquals(Borrow.UNKNOWN, m.shorting("X").borrow());
        assertEquals(false, m.shorting("X").restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"47\":12.5,\"48\":1,\"49\":1}"), Arrival.now());
        assertEquals(Borrow.HARD, m.shorting("X").borrow());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"48\":0,\"11\":90}"), Arrival.now());
        assertEquals(Borrow.EASY, m.shorting("X").borrow());
        assertEquals(true, m.shorting("X").restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"49\":0}"), Arrival.now());
        assertEquals(Borrow.NONE, m.shorting("X").borrow());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"49\":-1}"), Arrival.now());
        assertEquals(Borrow.UNKNOWN, m.shorting("X").borrow());
    }
}
