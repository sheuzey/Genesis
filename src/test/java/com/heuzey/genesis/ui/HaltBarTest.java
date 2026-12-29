package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.Halt.Level;
import com.heuzey.genesis.feed.Halt.Mark;
import com.heuzey.genesis.feed.Halt.Phase;
import com.heuzey.genesis.ui.HaltBar.Words;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HaltBarTest {

    private static final Instant TEN = Instant.parse("2026-12-28T15:00:00Z");
    private static final List<Level> RANGE = List.of(new Level(Mark.REOPEN_HIGH, 57_800), new Level(Mark.REOPEN_LOW, 45_000), new Level(Mark.REFERENCE, 55_000));

    @Test
    void aPauseCountsDownAndSaysTheRange() {
        Halt h = new Halt(Phase.HALTED, "Volatility pause", true, TEN, TEN.plusSeconds(300), 0, RANGE);
        assertEquals(new Words("PAUSED", "Volatility pause", "Reopens in 4:59 or later", "Can reopen from 4.50 to 5.78", "Since 10:00:00"),
                Words.of(h, TEN.plusMillis(1_200)));
        assertEquals("Reopens in 0:01 or later", Words.of(h, TEN.plusMillis(299_500)).when());
        assertEquals("Can reopen any moment", Words.of(h, TEN.plusSeconds(300)).when());
    }

    @Test
    void aLongerPauseSaysThatTheRangeGotWider() {
        Halt h = new Halt(Phase.QUOTING, "Volatility pause", true, TEN, TEN.plusSeconds(600), 1, RANGE);
        assertEquals(new Words("PAUSED", "Volatility pause", "Reopens in 5:00 or later", "Can reopen from 4.50 to 5.78, or now further on one side",
                "Since 10:00:00, extended once"), Words.of(h, TEN.plusSeconds(300)));
    }

    @Test
    void aRangeFromTheExchangeIsCertainAlsoWhenThePauseGetsLonger() {
        Halt h = new Halt(Phase.HALTED, "Volatility pause", true, TEN, TEN.plusSeconds(600), 1, RANGE, true);
        assertEquals("Can reopen from 4.50 to 5.78", Words.of(h, TEN).prices());
    }

    @Test
    void newsHaltsHaveNoTimeOrRange() {
        Halt h = new Halt(Phase.HALTED, "News pending", false, TEN, null, 0, List.of());
        assertEquals(new Words("HALTED", "News pending", "No reopening time yet", "No price range is given for this kind of halt", "Since 10:00:00"), Words.of(h, TEN.plusSeconds(5)));
        assertEquals("Since Dec 28, 10:00", Words.of(h, TEN.plusSeconds(90_000)).since());
        Halt quoting = new Halt(Phase.QUOTING, "News pending", false, TEN, null, 0, List.of());
        assertEquals("REOPENING", Words.of(quoting, TEN).state());
        assertEquals("Orders come in, trading is next", Words.of(quoting, TEN).when());
    }

    @Test
    void whatOnlyTheBrokerKnowsIsSaidThatWay() {
        Halt h = new Halt(Phase.HALTED, "", false, null, null, 0, List.of());
        assertEquals(new Words("HALTED", "Trading is halted", "No reopening time yet", "Schwab says so. No details have come", ""), Words.of(h, TEN));
    }
}
