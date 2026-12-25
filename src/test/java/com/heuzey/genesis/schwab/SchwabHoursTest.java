package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.orders.TradingDay;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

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
        assertEquals(Borrow.UNKNOWN, m.shorting("X", false).borrow());
        assertEquals(false, m.shorting("X", false).restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"47\":12.5,\"48\":1,\"49\":1}"), Arrival.now());
        assertEquals(Borrow.HARD, m.shorting("X", false).borrow());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"48\":0,\"11\":90}"), Arrival.now());
        assertEquals(Borrow.EASY, m.shorting("X", false).borrow());
        assertEquals(true, m.shorting("X", false).restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"49\":0}"), Arrival.now());
        assertEquals(Borrow.NONE, m.shorting("X", false).borrow());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"49\":-1}"), Arrival.now());
        assertEquals(Borrow.UNKNOWN, m.shorting("X", false).borrow());
    }

    @Test
    void onlyRegularHoursStartTheShortSaleRestriction() {
        SchwabMessages.TopMerger m = new SchwabMessages.TopMerger();
        assertNull(m.shorting("X", false).restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"3\":80,\"11\":0,\"12\":100}"), Arrival.now());
        assertEquals(false, m.shorting("X", false).restricted(), "down 20% before the open");
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"3\":95,\"11\":90.01}"), Arrival.now());
        assertEquals(false, m.shorting("X", false).restricted());
        m.merge(Json.MAPPER.readTree("{\"key\":\"X\",\"3\":80}"), Arrival.now());
        assertEquals(false, m.shorting("X", false).restricted(), "down 20% after the close");
        assertNull(m.shorting("X", null).restricted(), "the day before is not known yet");
        assertEquals(true, m.shorting("X", true).restricted(), "carried over");
    }

    @Test
    void aRestrictionLastsThroughTheNextTradingDay() {
        // Thursday falls 10% below Wednesday's close. Friday is a holiday, so Monday is the next trading day.
        var prices = Json.MAPPER.readTree("{\"candles\":[" + day("2026-12-22", 99, 100) + "," + day("2026-12-23", 98, 100) + ","
                + day("2026-12-24", 90, 97) + "," + day("2026-12-28", 96, 98) + "," + day("2026-12-29", 95, 96) + "]}");
        assertEquals(false, SchwabMessages.carriedOver(prices, DATE));
        assertEquals(true, SchwabMessages.carriedOver(prices, LocalDate.of(2026, 12, 28)));
        assertEquals(false, SchwabMessages.carriedOver(prices, LocalDate.of(2026, 12, 29)));
        assertNull(SchwabMessages.carriedOver(prices, LocalDate.of(2026, 12, 23)));
        assertNull(SchwabMessages.carriedOver(Json.MAPPER.readTree("{\"candles\":[],\"empty\":true}"), DATE));
    }

    @Test
    void aMinuteIsReadWhicheverFieldItsPricesStartAt() {
        Bar expected = Bar.of(1_767_623_460, 100_000, 120_000, 90_000, 110_000, 1_500);
        assertEquals(expected, SchwabMessages.minute(Json.MAPPER.readTree("{\"1\":530,\"2\":10,\"3\":12,\"4\":9,\"5\":11,\"6\":1500,\"7\":1767623460000}")));
        assertEquals(expected, SchwabMessages.minute(Json.MAPPER.readTree("{\"1\":10,\"2\":12,\"3\":9,\"4\":11,\"5\":1500,\"6\":530,\"7\":1767623460000}")));
        assertNull(SchwabMessages.minute(Json.MAPPER.readTree("{\"1\":530,\"7\":1767623460000}")));
        assertNull(SchwabMessages.minute(Json.MAPPER.readTree("{\"1\":530,\"2\":10,\"3\":12,\"4\":9,\"5\":11,\"6\":1500}")));
    }

    static String day(String date, double low, double close) {
        long at = LocalDate.parse(date).atStartOfDay(ZoneId.of("America/Chicago")).toInstant().toEpochMilli();
        return "{\"open\":" + close + ",\"high\":" + close + ",\"low\":" + low + ",\"close\":" + close + ",\"volume\":1,\"datetime\":" + at + "}";
    }
}
