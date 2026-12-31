package com.heuzey.genesis.feed;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

class CheckedPricesTest {

    private static final long FOUR = Instant.parse("2026-12-31T21:00:00Z").getEpochSecond();
    private static final Instant FROM = Instant.ofEpochSecond(FOUR);
    /** SPY at the close on that day, as Schwab has it. */
    private static final Bar WICK = Bar.of(FOUR, 7_231_400, 7_300_455, 7_226_400, 7_230_500, 13_867_778);

    private static PriceHistory schwab(Bar... bars) {
        return new PriceHistory() {
            @Override
            public List<Bar> minutes(String symbol, int size, Instant from) {
                return List.of(bars);
            }

            @Override
            public Older older() {
                return (symbol, size, before) -> List.of(bars[0]);
            }

            @Override
            public List<Bar> days(String symbol) {
                return List.of(bars[0]);
            }
        };
    }

    @Test
    void aReportAtAnAveragePriceMakesNoWick() throws Exception {
        Bar normal = Bar.of(FOUR + 60, 7_230_000, 7_231_000, 7_229_000, 7_230_000, 500);
        Bar night = Bar.of(FOUR + 120, 7_230_000, 7_230_100, 7_229_900, 7_230_000, 20);
        PriceHistory prices = new CheckedPrices(schwab(WICK, normal, night), (symbol, size, from) -> {
            assertEquals("SPY 1 " + FROM, symbol + " " + size + " " + from);
            // The other source has its own odd prices, and no candle for each minute.
            return List.of(Bar.of(FOUR, 7_231_400, 7_235_300, 7_226_400, 7_230_500, 13_871_779), Bar.of(FOUR + 60, 7_250_000, 7_290_000, 7_100_000, 7_230_000, 9_000));
        });
        List<Bar> bars = prices.minutes("SPY", 1, FROM);
        assertEquals(List.of(Bar.of(FOUR, 7_231_400, 7_235_300, 7_226_400, 7_230_500, 13_867_778), normal, night), bars);
        assertSame(normal, bars.get(1));
        assertEquals(new PriceHistory.Read(bars, true), prices.read("SPY", 1, FROM));
        assertEquals(List.of(WICK), prices.days("SPY"));
        assertEquals(List.of(WICK), prices.older().older("SPY", 1, FROM));
    }

    @Test
    void anOpenOrCloseThatOnlyOneHasIsReplacedToo() {
        // QQQ on the same day at 8:38 and 8:50.
        assertEquals(Bar.of(1, 6_661_400, 6_661_400, 6_659_500, 6_659_500, 2_293),
                Bar.of(1, 6_696_300, 6_696_300, 6_659_500, 6_659_500, 2_293).within(Bar.of(1, 6_661_400, 6_661_400, 6_659_500, 6_659_500, 2_692)));
        assertEquals(Bar.of(1, 6_669_500, 6_673_800, 6_669_500, 6_672_900, 6_722),
                Bar.of(1, 6_696_300, 6_696_300, 6_669_500, 6_672_900, 6_722).within(Bar.of(1, 6_669_500, 6_673_800, 6_669_500, 6_672_900, 7_860)));
        assertEquals(Bar.of(1, 100, 110, 100, 105, 7), Bar.of(1, 100, 110, 90, 90, 7).within(Bar.of(1, 101, 120, 100, 105, 9)));
        // SPY on 2026-12-20 at 21:05. With nothing in common it is Alpaca that is odd.
        Bar night = Bar.of(1, 7_267_400, 7_268_000, 7_267_400, 7_268_000, 7);
        assertSame(night, night.within(Bar.of(1, 7_261_600, 7_265_000, 7_261_600, 7_265_000, 9)));
    }

    @Test
    void withoutTheSecondSourceTheFirstIsShownAsItIs() throws Exception {
        assertEquals(new PriceHistory.Read(List.of(WICK), false), new CheckedPrices(schwab(WICK), (symbol, size, from) -> {
            throw new IOException("Alpaca answered HTTP 500 for prices");
        }).read("SPY", 1, FROM));
        CountDownLatch stopped = new CountDownLatch(1);
        assertEquals(new PriceHistory.Read(List.of(WICK), false), new CheckedPrices(schwab(WICK), (symbol, size, from) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                stopped.countDown();
            }
            return List.of();
        }, 20).read("SPY", 1, FROM));
        stopped.await();
    }
}
