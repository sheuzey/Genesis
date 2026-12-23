package com.heuzey.genesis.feed;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FeedTest {

    @Test
    void iexIsOpenFromEightToFiveEasternOnWeekdays() {
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T12:59:59Z")));
        assertTrue(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T13:00:00Z")));
        assertTrue(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T21:59:59Z")));
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-05T22:00:00Z")));
        assertFalse(FeedInfo.IEX.isOpen(Instant.parse("2026-01-03T17:00:00Z")));
        assertTrue(FeedInfo.TEST.isOpen(Instant.parse("2026-01-03T17:00:00Z")));
    }

    @Test
    void theContextCleansSymbolsAndTellsEveryView() {
        SymbolContext c = new SymbolContext();
        List<String> seen = new ArrayList<>();
        c.onChange(seen::add);
        c.onChange(seen::add);
        assertTrue(c.load(" aapl "));
        assertFalse(c.load("AA PL"));
        assertFalse(c.load("123"));
        assertTrue(c.load("brk.b"));
        assertEquals(List.of("AAPL", "AAPL", "BRK.B", "BRK.B"), seen);
        assertEquals("BRK.B", c.symbol().orElseThrow());
    }

    @Test
    void blankTextClearsTheSymbolOnce() {
        SymbolContext c = new SymbolContext();
        List<String> seen = new ArrayList<>();
        c.onChange(seen::add);
        assertTrue(c.load(""));
        c.load("AAPL");
        assertTrue(c.load("  "));
        assertTrue(c.load(""));
        c.load("MSFT");
        assertEquals(Arrays.asList("AAPL", null, "MSFT"), seen);
    }
}
