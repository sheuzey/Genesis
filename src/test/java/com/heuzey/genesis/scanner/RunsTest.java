package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.scanner.Runs.Rule;
import com.heuzey.genesis.scanner.Runs.Run;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunsTest {

    private static final Rule RULE = new Rule(5, 2, Px.DOLLAR, 20 * Px.DOLLAR);
    /** It trades 1 million shares on a usual day, so 25,641 within 2 minutes are 5 times as fast as usual. */
    private static final Listing LISTING = new Listing("UP", "Up Inc.", 2 * Px.DOLLAR, 1_000_000, null);

    private final List<Run> begun = new ArrayList<>();
    private final Runs runs = new Runs(begun::add);
    private Instant now = Instant.parse("2026-01-05T15:00:00Z");

    @BeforeEach
    void start() {
        runs.follow(Map.of(LISTING, 2 * Px.DOLLAR), RULE);
    }

    /** One trade a second. */
    private void trades(int count, double price, long size) {
        for (int i = 0; i < count; i++) {
            now = now.plusSeconds(1);
            runs.trade("UP", Math.round(price * Px.DOLLAR), size, true, now);
        }
    }

    private Run newest() {
        return runs.list(now).getFirst();
    }

    @Test
    void beginsWithTheTradeThatReachesTheRise() {
        trades(20, 2.00, 2_000);
        trades(5, 2.09, 2_000);
        assertEquals(List.of(), begun);
        trades(1, 2.10, 2_000);
        // One price alone could be wrong.
        assertEquals(List.of(), begun);
        trades(1, 2.10, 2_000);
        assertEquals(1, begun.size());
        Run r = begun.getFirst();
        assertEquals(now, r.since());
        assertEquals(21_000, r.price());
        assertEquals(5, r.rise(), 0.001);
        assertEquals(54_000, r.shares());
        assertEquals(List.of(r), runs.list(now));
    }

    @Test
    void oneOddPriceIsNoRun() {
        trades(30, 2.00, 2_000);
        trades(1, 2.60, 2_000);
        trades(10, 2.00, 2_000);
        trades(1, 1.50, 2_000);
        trades(10, 2.00, 2_000);
        assertEquals(List.of(), begun);
    }

    @Test
    void needsEnoughTradesAndShares() {
        trades(30, 2.00, 100);
        trades(30, 2.20, 100);
        assertEquals(List.of(), begun, "slower than five times the usual");
        trades(8, 2.20, 3_000);
        assertEquals(1, begun.size());
    }

    @Test
    void aSlowRiseIsNoRun() {
        for (int i = 0; i < 40; i++) {
            trades(15, 2.00 + i * 0.01, 2_000);
        }
        assertEquals(List.of(), begun);
    }

    @Test
    void aStockThatHardlyTradedRunsFromItsLastPrice() {
        trades(1, 2.00, 100);
        now = now.plusSeconds(3_600);
        trades(12, 2.40, 5_000);
        assertEquals(1, begun.size());
        assertEquals(20, begun.getFirst().rise(), 0.001);
    }

    @Test
    void oddLotsCountAsSharesButNotAsPrices() {
        trades(20, 2.00, 2_000);
        for (int i = 0; i < 20; i++) {
            runs.trade("UP", 30_000, 50, false, now);
        }
        assertEquals(List.of(), begun);
        trades(2, 2.20, 2_000);
        assertEquals(45_000, begun.getFirst().shares());
    }

    @Test
    void endsWhenHalfOfTheRiseIsGoneAndIsNewsAgainAfterAQuietTime() {
        trades(20, 2.00, 2_000);
        trades(5, 2.20, 2_000);
        Instant first = begun.getFirst().since();
        trades(5, 2.06, 2_000);
        assertTrue(newest().isOn());
        trades(5, 2.04, 2_000);
        assertFalse(newest().isOn());
        trades(5, 2.20, 2_000);
        assertTrue(newest().isOn());
        assertEquals(first, newest().since(), "still the same run");

        now = now.plusSeconds(300);
        trades(20, 2.20, 2_000);
        assertFalse(newest().isOn());
        trades(5, 2.40, 2_000);
        assertTrue(newest().since().isAfter(first), "another run");
        assertEquals(1, begun.size(), "but too soon for another sound");

        now = now.plusSeconds(660);
        trades(20, 2.40, 2_000);
        trades(5, 2.60, 2_000);
        assertEquals(2, begun.size());
        trades(1, 2.60, 100);
        assertEquals(List.of(), runs.list(now.plusSeconds(1_900)));
    }

    @Test
    void aRunThatIsOverKeepsTheTimeWhenItBegan() {
        trades(20, 2.00, 2_000);
        trades(5, 2.20, 2_000);
        trades(5, 2.00, 2_000);
        Run over = newest();
        assertFalse(over.isOn());
        now = now.plusSeconds(700);
        trades(30, 2.00, 2_000);
        assertEquals(over.since(), newest().since());
        assertEquals(over.lastOn(), newest().lastOn());
        assertFalse(newest().isOn());
    }

    @Test
    void whatAStockDidDuringABreakIsNoJump() {
        trades(20, 2.00, 2_000);
        now = now.plusSeconds(600);
        runs.restart(Map.of("UP", 23_000L, "OTHER", 1L));
        trades(20, 2.30, 2_000);
        assertEquals(List.of(), begun);
        trades(5, 2.45, 2_000);
        assertEquals(1, begun.size());
        assertEquals(6.5, begun.getFirst().rise(), 0.1);
    }

    @Test
    void aShortBreakDoesNotHideARun() {
        trades(20, 2.00, 2_000);
        now = now.plusSeconds(10);
        runs.restart(Map.of("UP", 22_000L));
        trades(3, 2.20, 2_000);
        assertEquals(1, begun.size(), "it rose that much within two minutes");
    }

    @Test
    void beginsOnceThePriceIsOneThatTheUserWants() {
        runs.follow(Map.of(LISTING, 9_000L), new Rule(5, 2, Px.DOLLAR, 2 * Px.DOLLAR));
        trades(20, 0.90, 5_000);
        trades(5, 0.99, 5_000);
        assertEquals(List.of(), begun);
        trades(3, 1.01, 5_000);
        assertEquals(1, begun.size());
    }

    @Test
    void keepsWhatItKnowsUntilTheRuleChanges() {
        trades(20, 2.00, 2_000);
        trades(5, 2.20, 2_000);
        Listing other = new Listing("B", "", Px.DOLLAR, 0, null);
        runs.follow(Map.of(LISTING, 1L, other, Px.DOLLAR), RULE);
        assertEquals(1, runs.list(now).size());
        runs.follow(Map.of(LISTING, 1L), new Rule(5, 3, 0, 0));
        assertEquals(List.of(), runs.list(now));
        runs.follow(Map.of(), null);
        trades(5, 9, 90_000);
        assertEquals(1, begun.size());
    }
}
