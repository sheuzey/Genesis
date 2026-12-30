package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountDay.Entry;
import com.heuzey.genesis.feed.AccountDay.Execution;
import com.heuzey.genesis.feed.AccountDay.Holding;
import com.heuzey.genesis.feed.AccountDay.Status;
import com.heuzey.genesis.feed.FeedInfo;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DayResultTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    private int next;

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(LocalDate day, String time) {
        return day.atTime(LocalTime.parse(time)).atZone(FeedInfo.MARKET).toInstant();
    }

    /** @param fills shares, price and time, such as "100 10.50 09:31" */
    private Entry order(String instruction, long filled, String... fills) {
        List<Execution> parts = new ArrayList<>();
        for (String f : fills) {
            String[] p = f.split(" ");
            parts.add(new Execution(n(p[0]), n(p[1]), at(DAY, p[2])));
        }
        return new Entry("" + next++, "TEST", instruction, "LMT", 0, false, n("" + filled), n("" + filled), parts, Status.FILLED, at(DAY, "09:30"), null, "");
    }

    private static DayResult result(String opening, String close, String last, Entry... orders) {
        return DayResult.of("TEST", List.of(orders), DAY, n(opening), close == null ? null : n(close), last == null ? null : n(last), null);
    }

    private static void check(String realized, String open, DayResult r) {
        assertEquals(0, n(realized).compareTo(r.realized()), "realized " + r.realized());
        assertEquals(0, n(open).compareTo(r.open()), "open " + r.open());
        assertEquals(0, n(realized).add(n(open)).compareTo(r.total()));
    }

    @Test
    void aRoundTripIsRealizedWhicheverWayRound() {
        DayResult r = result("0", null, null, order("BUY", 100, "100 10.00 09:31"), order("SELL", 100, "100 10.25 09:40"));
        check("25", "0", r);
        assertEquals(2, r.trades());
        assertEquals(n("100"), r.bought());
        assertEquals(n("100"), r.sold());
        check("25", "0", result("0", null, null, order("SELL_SHORT", 100, "100 10.25 09:31"), order("BUY_TO_COVER", 100, "100 10.00 09:40")));
    }

    @Test
    void whatIsLeftCountsAtThePriceOfNow() {
        // 200 at an average of 10.10, then 50 sold.
        check("5", "-15", result("0", null, "10.00", order("BUY", 200, "100 10.00 09:31", "100 10.20 09:32"), order("SELL", 50, "50 10.20 09:40")));
        check("0", "20", result("0", null, "9.80", order("SELL_SHORT", 100, "100 10.00 09:31")));
        assertNull(result("0", null, null, order("BUY", 100, "100 10.00 09:31")).total());
    }

    @Test
    void sharesFromTheDayBeforeCountFromTheClose() {
        // Bought long ago, closed at 10 yesterday, half sold at 11, now at 12.
        DayResult r = result("100", "10.00", "12.00", order("SELL", 50, "50 11.00 09:31"));
        check("50", "100", r);
        assertEquals(n("50"), r.position());
        check("-50", "0", result("-50", "10.00", null, order("BUY_TO_COVER", 50, "50 11.00 09:31")));
        assertNull(result("100", null, "12.00", order("SELL", 50, "50 11.00 09:31")).total());
    }

    @Test
    void fillsCountInTheOrderTheyHappened() {
        // The list has the sale first, and one order fills on both sides of it.
        check("50", "50", result("0", null, "11.00", order("SELL", 100, "100 10.50 09:35"), order("BUY", 200, "100 10.00 09:31", "100 10.50 09:50")));
    }

    @Test
    void aTradeThroughZeroStartsANewPosition() {
        check("100", "50", result("0", null, "10.50", order("BUY", 100, "100 10.00 09:31"), order("SELL", 200, "200 11.00 09:40")));
    }

    @Test
    void withoutEveryPriceThereIsNoResult() {
        DayResult r = result("0", null, "10.00", order("BUY", 100, "40 10.00 09:31"));
        assertNull(r.realized());
        assertNull(r.open());
        assertEquals(n("100"), r.position());
        assertEquals(1, r.trades());
    }

    @Test
    void onlyThisDaysFillsCount() {
        Entry old = new Entry("9", "TEST", "BUY", "LMT GTC", 0, false, n("200"), n("200"), List.of(new Execution(n("100"), n("9.00"), at(DAY.minusDays(1), "15:00")),
                new Execution(n("100"), n("10.00"), at(DAY, "09:31"))), Status.FILLED, at(DAY.minusDays(1), "14:00"), null, "");
        DayResult r = result("100", "9.50", "10.00", old);
        check("0", "50", r);
        assertEquals(n("100"), r.bought());
        assertEquals(0, n("9.5").compareTo(old.average()));
        assertEquals(n("100"), DayResult.change(List.of(old), DAY));
    }

    // Shares from the day before

    private static AccountDay day(LocalDate date, long seconds, String held, Entry... orders) {
        return AccountDay.of(date, List.of(orders), held.equals("0") ? Map.of() : Map.of("TEST", new Holding(n(held), null, null)),
                Long.MAX_VALUE - 5 + Duration.ofSeconds(seconds).toNanos());
    }

    private static void opening(String expected, Openings o) {
        assertEquals(0, n(expected).compareTo(o.of("TEST")), "opening " + o.of("TEST"));
    }

    @Test
    void sharesBeforeTheFirstTradeAreWhatTheFillsDoNotExplain() {
        Openings o = new Openings();
        o.read(day(DAY, 0, "150", order("BUY", 100, "100 10.00 09:31")));
        opening("50", o);
        o.read(day(DAY.plusDays(1), 60, "150"));
        opening("150", o);
    }

    @Test
    void aFillThatOnlyOneOfTwoReadsKnowsOfChangesNothing() {
        Openings o = new Openings();
        o.read(day(DAY, 0, "0"));
        Entry buy = order("BUY", 100, "100 10.00 09:31");
        o.read(day(DAY, 3, "0", buy));
        opening("0", o);
        o.read(day(DAY, 6, "100", buy));
        o.read(day(DAY, 60, "0", buy));
        opening("0", o);
        o.read(day(DAY, 66, "0", buy));
        opening("0", o);
        // It stays that way, so it was no accident: the shares came from somewhere else.
        o.read(day(DAY, 70, "0", buy));
        opening("-100", o);
    }

    // The day itself

    @Test
    void aDayHasItsOwnOrdersAndThoseStillOpen() {
        LocalDate before = DAY.minusDays(1);
        List<Entry> all = List.of(entry("open", Status.WORKING, before, null), entry("old", Status.CANCELLED, before, before),
                entry("ended today", Status.CANCELLED, before, DAY), entry("today", Status.REJECTED, DAY, null));
        assertEquals(List.of("open", "ended today", "today"), AccountDay.of(DAY, all, Map.of(), 0).orders().stream().map(Entry::id).toList());
    }

    private static Entry entry(String id, Status status, LocalDate entered, LocalDate ended) {
        return new Entry(id, "TEST", "BUY", "LMT", 100_000, false, n("100"), n("0"), List.of(), status, at(entered, "10:00"),
                ended == null ? null : at(ended, "11:00"), "");
    }

    @Test
    void ordersAreActiveFilledOrNeither() {
        assertEquals(Group.ACTIVE, Group.of(entry("1", Status.WORKING, DAY, null)));
        assertEquals(Group.UNFILLED, Group.of(entry("1", Status.REJECTED, DAY, DAY)));
        assertEquals(Group.FILLED, Group.of(order("BUY", 100, "100 10.00 09:31")));
        assertEquals(Group.FILLED, Group.of(new Entry("1", "TEST", "BUY", "LMT", 0, false, n("100"), n("40"), List.of(), Status.CANCELLED, null, null, "")));
        assertEquals(Group.ACTIVE, Group.of(new Entry("1", "TEST", "BUY", "LMT", 0, false, n("100"), n("40"), List.of(), Status.WORKING, null, null, "")));
    }

    @Test
    void theBestNumberIsTheOneFromTheTradesAndElseTheBrokers() {
        assertEquals(0, n("25").compareTo(result("0", null, null, order("BUY", 100, "100 10.00 09:31"), order("SELL", 100, "100 10.25 09:40")).best()));
        assertNull(result("0", null, null).best());
        DayResult held = DayResult.of("TEST", List.of(), DAY, n("100"), null, n("10"), n("-7"));
        assertEquals(n("-7"), held.best());
        // A trade without its price.
        assertEquals(n("-7"), DayResult.of("TEST", List.of(order("BUY", 100)), DAY, n("0"), null, n("10"), n("-7")).best());
    }
}
