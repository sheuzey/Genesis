package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.StockHalt;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HaltListTest {

    private final TestClock clock = new TestClock();
    private final List<StockHalt> live = new ArrayList<>();
    private List<Halted> listed = new ArrayList<>();

    private static String item(String symbol, String code, String date, String time, String resumes) {
        return "<item><title>" + symbol + "</title><ndaq:HaltDate>" + date + "</ndaq:HaltDate><ndaq:HaltTime>" + time + "</ndaq:HaltTime><ndaq:IssueSymbol>" + symbol
                + "</ndaq:IssueSymbol><ndaq:IssueName>" + symbol + " &amp; Co </ndaq:IssueName><ndaq:ReasonCode>" + code + "</ndaq:ReasonCode>"
                + (resumes.isEmpty() ? "<ndaq:ResumptionDate /><ndaq:ResumptionTradeTime />" : "<ndaq:ResumptionDate>" + date + "</ndaq:ResumptionDate><ndaq:ResumptionTradeTime>" + resumes
                + "</ndaq:ResumptionTradeTime>") + "<description><![CDATA[<table><tr><td>" + symbol + "</td></tr></table>]]></description></item>";
    }

    /** As Nasdaq sends it, with a mark at its beginning. */
    private static byte[] list(String... items) {
        return ("\uFEFF<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<rss version=\"2.0\" xmlns:ndaq=\"http://www.nasdaqtrader.com/\"><channel><title>NASDAQTrader.com</title><ndaq:numItems>3</ndaq:numItems>"
                + String.join("\n", items) + "</channel></rss>").getBytes(StandardCharsets.UTF_8);
    }

    private static Halt on(String since) {
        return new Halt(Halt.Phase.HALTED, "News pending", false, Instant.parse(since), null, 0, List.of());
    }

    private static Halt over(String since) {
        return new Halt(Halt.Phase.TRADING, "", false, Instant.parse(since), null, 0, List.of());
    }

    private static Halt until(String since, String earliest) {
        return new Halt(Halt.Phase.HALTED, "Volatility pause", true, Instant.parse(since), Instant.parse(earliest), 0, List.of());
    }

    private static List<String> symbols(HaltList halts) {
        return halts.now().stream().map(h -> h.symbol() + (h.halt().isOn() ? "" : " over")).toList();
    }

    private HaltList halts(Scanner scanner) {
        HaltList halts = new HaltList(() -> live, () -> listed, scanner, clock);
        halts.read();
        return halts;
    }

    @Test
    void readsTheListOfTheExchanges() throws Exception {
        List<Halted> all = ListedHalts.parse(new ByteArrayInputStream(list(item("WNW", "LUDP", "12/31/2026", "15:51:50.523", "16:00:00"), item("TANH", "T12", "12/18/2026", "10:12:04", ""),
                item("BRK.B", "ZZ", "07/01/2026", "10:00:00", ""), item("BIII=", "M", "12/31/2026", "11:54:21.783", "11:59:27"), item("BAD", "M", "", "", ""))));
        assertEquals(List.of("WNW", "TANH", "BRK/B"), all.stream().map(Halted::symbol).toList());
        assertEquals("WNW & Co", all.getFirst().name());
        assertEquals(new Halt(Halt.Phase.HALTED, "Volatility pause", true, Instant.parse("2026-12-31T20:51:50.523Z"), Instant.parse("2026-12-31T21:00:00Z"), 0, List.of()), all.getFirst().halt());
        assertEquals("The exchange asked the company for information", all.get(1).halt().reason());
        assertNull(all.get(1).halt().earliest());
        assertEquals("Code ZZ", all.get(2).halt().reason());
        // The tapes have the same letter for something else.
        List<Halted> letters = ListedHalts.parse(new ByteArrayInputStream(list(item("GONE", "D", "12/31/2026", "10:00:00", ""), item("ODD", "P", "12/31/2026", "10:00:00", ""),
                item("BARE", "", "12/31/2026", "10:00:00", ""), item("PAUSE", "M", "12/31/2026", "10:00:00", ""))));
        assertEquals(List.of("Removed from its exchange", "Code P", "", "Volatility pause"), letters.stream().map(h -> h.halt().reason()).toList());
        assertEquals(Instant.parse("2026-07-01T14:00:00Z"), all.get(2).halt().since(), "summer time");
        assertThrows(IOException.class, () -> ListedHalts.parse(new ByteArrayInputStream("<html><p>Busy".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void readsNothingFromOutsideTheList() {
        byte[] evil = "<!DOCTYPE rss [<!ENTITY e SYSTEM \"file:///etc/hosts\">]><rss><channel><item><IssueSymbol>&e;</IssueSymbol></item></channel></rss>".getBytes(StandardCharsets.UTF_8);
        try {
            assertEquals(List.of(), ListedHalts.parse(new ByteArrayInputStream(evil)));
        } catch (IOException e) {
            assertEquals("Nasdaq sent a list of halts that cannot be read", e.getMessage());
        }
    }

    @Test
    void theNewestHaltsComeFirstAndThoseThatEndedLast() {
        live.add(new StockHalt("OLD", on("2026-01-05T13:00:00Z")));
        live.add(new StockHalt("NEW", on("2026-01-05T13:59:00Z")));
        live.add(new StockHalt("DONE", over("2026-01-05T13:58:00Z")));
        listed.add(new Halted("LONG", "Long Co", on("2025-10-01T13:00:00Z")));
        HaltList halts = halts(null);
        assertEquals(List.of("NEW", "OLD", "LONG", "DONE over"), symbols(halts));
        assertEquals("Long Co", halts.now().get(2).name());
        clock.now = Instant.parse("2026-01-05T14:03:01Z");
        live.removeLast();
        assertEquals(List.of("NEW", "OLD", "LONG"), symbols(halts));
    }

    @Test
    void theTradeFeedKnowsMoreThanTheList() {
        live.add(new StockHalt("BOTH", on("2026-01-05T13:59:30Z")));
        listed.add(new Halted("BOTH", "Both Co", until("2026-01-05T13:40:00Z", "2026-01-05T13:45:00Z")));
        assertEquals(List.of(new Halted("BOTH", "Both Co", on("2026-01-05T13:59:30Z"))), halts(null).now());
    }

    @Test
    void theListEndsAHaltWhoseEndTheFeedMissed() {
        live.add(new StockHalt("PAUSE", until("2026-01-05T13:50:00.4Z", "2026-01-05T13:55:00.4Z")));
        live.add(new StockHalt("NEWS", on("2026-01-05T13:00:00Z")));
        live.add(new StockHalt("AGAIN", until("2026-01-05T13:56:30Z", "2026-01-05T14:01:30Z")));
        listed.add(new Halted("PAUSE", "", until("2026-01-05T13:50:00Z", "2026-01-05T13:55:00Z")));
        listed.add(new Halted("NEWS", "", until("2026-01-05T13:00:00Z", "2026-01-05T13:57:00Z")));
        listed.add(new Halted("AGAIN", "", until("2026-01-05T13:51:00Z", "2026-01-05T13:56:00Z")));
        assertEquals(List.of("AGAIN", "NEWS over"), symbols(halts(null)), "the other one ended five minutes ago");
        assertEquals(Instant.parse("2026-01-05T13:57:00Z"), halts(null).now().getLast().halt().since());
        clock.now = Instant.parse("2026-01-05T13:57:30Z");
        assertEquals(List.of("AGAIN", "NEWS", "PAUSE over"), symbols(halts(null)), "the feed may just be a moment later");
    }

    @Test
    void aPauseThatTakesLongerIsNotOver() {
        Halt first = until("2026-01-05T13:50:00Z", "2026-01-05T14:00:00Z");
        live.add(new StockHalt("ONCE", new Halt(first.phase(), first.reason(), true, first.since(), first.earliest(), 1, List.of())));
        live.add(new StockHalt("TWICE", new Halt(first.phase(), first.reason(), true, first.since().minusSeconds(300), Instant.parse("2026-01-05T13:55:00.5Z"), 2, List.of())));
        listed.add(new Halted("ONCE", "", until("2026-01-05T13:50:00Z", "2026-01-05T13:55:00Z")));
        listed.add(new Halted("TWICE", "", until("2026-01-05T13:45:00Z", "2026-01-05T13:55:00Z")));
        assertEquals(List.of("ONCE", "TWICE"), symbols(halts(null)));
        listed.set(1, new Halted("TWICE", "", until("2026-01-05T13:45:00Z", "2026-01-05T13:57:00Z")));
        assertEquals(List.of("ONCE", "TWICE over"), symbols(halts(null)));
    }

    @Test
    void oneFromTheListEndsAtItsTime() {
        listed.add(new Halted("A", "", until("2026-01-05T13:40:00Z", "2026-01-05T13:45:00Z")));
        listed.add(new Halted("A", "", until("2026-01-05T13:56:00Z", "2026-01-05T14:01:00Z")));
        listed.add(new Halted("B", "", until("2026-01-05T13:40:00Z", "2026-01-05T13:45:00Z")));
        HaltList halts = halts(null);
        assertEquals(List.of("A"), symbols(halts));
        assertEquals(Instant.parse("2026-01-05T14:01:00Z"), halts.now().getFirst().halt().earliest());
        clock.now = Instant.parse("2026-01-05T14:01:00Z");
        assertEquals(List.of("A over"), symbols(halts));
        clock.now = Instant.parse("2026-01-05T14:06:01Z");
        assertEquals(List.of(), symbols(halts));
    }

    @Test
    void aStockThatTradesAgainIsNotHalted() {
        Scanner scanner = new Scanner(new MadeUpScan(), Map::of, null);
        scanner.scan();
        // The made-up stocks trade all the time.
        listed.add(new Halted("RUNR", "", on("2026-01-05T13:59:30Z")));
        listed.add(new Halted("OTHER", "", on("2026-01-05T13:59:20Z")));
        assertEquals(List.of("OTHER"), symbols(halts(scanner)));
    }

    @Test
    void saysWhenTheListCannotBeRead() throws Exception {
        try (FakeHttp http = new FakeHttp("/halts", x -> FakeHttp.answer(x, 503, ""))) {
            HaltList halts = new HaltList(() -> live, new ListedHalts(HttpClient.newHttpClient(), http.uri().resolve("/halts")), null, clock);
            live.add(new StockHalt("LIVE", on("2026-01-05T13:59:30Z")));
            halts.read();
            assertEquals("Halts from before Genesis started may be missing: Nasdaq answered HTTP 503", halts.problem());
            assertEquals(List.of("LIVE"), symbols(halts));
        }
    }
}
