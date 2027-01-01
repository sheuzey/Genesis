package com.heuzey.genesis.ui;

import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.facts.Dilution;
import com.heuzey.genesis.facts.Dilution.Reason;
import com.heuzey.genesis.facts.Dilution.Weight;
import com.heuzey.genesis.facts.Shares;
import com.heuzey.genesis.facts.Shorts;
import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.facts.Splits;
import com.heuzey.genesis.facts.StockFacts;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent.Limits;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.secrets.SecretStore;
import com.heuzey.genesis.testing.Fx;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

class FactsBarTest {

    private static final LocalDate TODAY = LocalDate.now();

    private StockFacts.Source<Shares> shares = s -> new Shares(4_000_000, TODAY.minusDays(20));
    private StockFacts.Source<Splits> splits = s -> null;
    private StockFacts.Source<Shorts> shorts = s -> new Shorts(500_000, TODAY.minusDays(15), new BigDecimal("2.34"));
    private StockFacts.Source<Dilution> dilution = s -> new Dilution(List.of());

    @BeforeAll
    static void toolkit() {
        Fx.start();
    }

    /** What each part says, by its name. */
    private static Map<String, String> read(FactsBar bar) {
        return bar.view().getChildrenUnmodifiable().stream().map(n -> ((VBox) n).getChildren())
                .collect(Collectors.toMap(c -> ((Label) c.getFirst()).getText(), c -> ((Label) c.getLast()).getText()));
    }

    private Map<String, String> shown(Top top, long usual, Limits limits) throws Exception {
        StockFacts facts = new StockFacts(shares, shorts, splits, dilution);
        FactsBar[] bar = new FactsBar[1];
        Fx.run(() -> bar[0] = new FactsBar(facts, page -> {
        }));
        List.of("first", "second").forEach(time -> {
            try {
                Fx.run(() -> bar[0].show("TEST", top, new KeyLevels(0, 0, 0, 20_000), usual, limits, false));
                until("the facts", () -> List.of(facts.shares("TEST"), facts.shorts("TEST"), facts.splits("TEST"), facts.dilution("TEST")).stream().noneMatch(f -> f.state() == StockFacts.State.LOADING));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        return read(bar[0]);
    }

    private static Splits splits(int... days) {
        return new Splits(Arrays.stream(days).mapToObj(d -> new Split(TODAY.plusDays(d), BigDecimal.ONE, BigDecimal.valueOf(d > 0 ? 7 : 40))).toList());
    }

    private static Top top(long last, long volume) {
        return new Top("TEST", last - 100, last + 100, last, volume, Arrival.now());
    }

    @Test
    void saysWhatMattersAboutTheStock() throws Exception {
        Map<String, String> all = shown(top(26_000, 7_500_000), 1_000_000, new Limits("TEST", 28_000, 24_000, Instant.EPOCH));
        assertEquals(Map.of("FLOAT", "4.0M", "CHANGE", "+30.0%", "REL VOL", "7.5x", "SHORT", "12.5%", "REV SPLIT", "none", "HALTS AT", "2.40–2.80", "DILUTION", "no sign"), all);
    }

    @Test
    void whatIsNotKnownIsNotANumber() throws Exception {
        shares = s -> {
            throw new SecretStore.Missing("Add a key");
        };
        dilution = s -> null;
        Map<String, String> all = shown(null, 0, null);
        assertEquals(Map.of("FLOAT", "add key", "CHANGE", "–", "REL VOL", "–", "SHORT", "500K", "REV SPLIT", "none", "HALTS AT", "–", "DILUTION", "–"), all);
    }

    @Test
    void aFloatFromBeforeASplitIsInDoubt() throws Exception {
        splits = s -> splits(-3);
        dilution = s -> new Dilution(List.of(new Reason(Weight.SOME, "OPEN SHELF", "Registered", TODAY, null), new Reason(Weight.HIGH, "OFFERING", "Sold", TODAY.minusDays(9), null)));
        Map<String, String> all = shown(top(20_000, 1), 1, null);
        assertEquals("4.0M?", all.get("FLOAT"));
        assertTrue(all.get("REV SPLIT").startsWith("1:40 "), all.get("REV SPLIT"));
        assertEquals("OFFERING +1", all.get("DILUTION"));
        assertEquals("+0.0%", all.get("CHANGE"));
        splits = s -> splits(3);
        assertEquals("4.0M", shown(null, 0, null).get("FLOAT"), "one that is only announced changes nothing yet");
        splits = s -> splits(3, -3);
        all = shown(null, 0, null);
        assertEquals("4.0M?", all.get("FLOAT"), "the next one does not hide the last one");
        assertTrue(all.get("REV SPLIT").startsWith("1:7 "), all.get("REV SPLIT"));
    }

    @Test
    void sharesFromBeforeAndAfterASplitAreNotCompared() throws Exception {
        // The float is 20 days old and the short interest 15.
        splits = s -> splits(-3);
        assertEquals("12.5%", shown(null, 0, null).get("SHORT"), "both are from before");
        splits = s -> splits(-30);
        assertEquals("12.5%", shown(null, 0, null).get("SHORT"), "both are from after it");
        splits = s -> splits(-17);
        assertEquals("500K", shown(null, 0, null).get("SHORT"), "the float is from before");
        shares = s -> new Shares(4_000_000, TODAY.minusDays(1));
        splits = s -> splits(-3);
        assertEquals("500K?", shown(null, 0, null).get("SHORT"), "the short interest is from before");
        shares = s -> null;
        assertEquals("500K?", shown(null, 0, null).get("SHORT"));
        splits = s -> splits(3);
        assertEquals("500K", shown(null, 0, null).get("SHORT"));
    }

    @Test
    void itsHeightDoesNotDependOnWhatItSays() throws Exception {
        Fx.run(() -> {
            FactsBar bar = new FactsBar(new StockFacts(null, null, null, null), page -> {
            });
            VBox box = new VBox(bar.view());
            new Scene(box, 400, 400);
            box.applyCss();
            box.layout();
            double empty = bar.view().getHeight();
            bar.show("TEST", top(26_000, 7_500_000), new KeyLevels(0, 0, 0, 20_000), 1, new Limits("TEST", 1_228_000, 1_124_000, Instant.EPOCH), true);
            box.layout();
            assertEquals(empty, bar.view().getHeight());
            assertTrue(empty > 30 && empty < 80, "two lines in a narrow window, but is " + empty);
        });
    }
}
