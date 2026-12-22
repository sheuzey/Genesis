package com.heuzey.genesis.ui;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LadderCanvasTest {

    @Test
    void profitIsShortEnoughForItsColumn() {
        assertEquals("+12.50", LadderCanvas.money(new BigDecimal("12.5")));
        assertEquals("-1,234.57", LadderCanvas.money(new BigDecimal("-1234.567")));
        assertEquals("0.00", LadderCanvas.money(new BigDecimal("-0.001")));
        assertEquals("+12,346", LadderCanvas.money(new BigDecimal("12345.67")));
    }
}
