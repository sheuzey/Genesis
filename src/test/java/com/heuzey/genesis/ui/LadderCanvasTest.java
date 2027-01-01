package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Side;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LadderCanvasTest {

    @Test
    void profitIsShortEnoughForItsColumn() {
        assertEquals("+12.50", LadderCanvas.money(new BigDecimal("12.5")));
        assertEquals("-1,234.57", LadderCanvas.money(new BigDecimal("-1234.567")));
        assertEquals("0.00", LadderCanvas.money(new BigDecimal("-0.001")));
        assertEquals("+12,346", LadderCanvas.money(new BigDecimal("12345.67")));
    }

    @Test
    void theVolumeColumnMovesTheOthersAndTakesNoClicks() {
        LadderCanvas canvas = new LadderCanvas();
        canvas.resize(1_000, 500);
        assertEquals(Side.BUY, canvas.orderColumn(10));
        assertEquals(Side.BUY, canvas.sizeColumn(230));
        assertEquals(Side.SELL, canvas.sizeColumn(660));
        canvas.showVolume(true);
        assertNull(canvas.orderColumn(10));
        assertNull(canvas.sizeColumn(10));
        assertEquals(Side.BUY, canvas.orderColumn(230));
        assertTrue(canvas.onClose(315));
        assertFalse(canvas.onClose(290));
        assertEquals(Side.BUY, canvas.sizeColumn(330));
        assertNull(canvas.sizeColumn(500), "the prices");
        assertEquals(Side.SELL, canvas.sizeColumn(700));
        assertEquals(Side.SELL, canvas.orderColumn(720));
        canvas.showVolume(false);
        assertEquals(Side.BUY, canvas.orderColumn(10));
    }

    @Test
    void largeNumbersAreShort() {
        assertEquals(List.of("0", "950", "1.0K", "12.5K", "100K", "1.0M", "8.2M", "-3.1M", "1.3B"),
                Stream.of(0L, 950L, 1_000L, 12_500L, 99_960L, 999_600L, 8_200_000L, -3_100_000L, 1_300_000_000L).map(Look::brief).toList());
    }
}
