package com.heuzey.genesis.facts;

import com.heuzey.genesis.facts.Dilution.Reason;
import com.heuzey.genesis.facts.Dilution.Weight;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;

/** Made-up facts for the simulated market. Those of a stock are always the same. */
public final class MadeUpFacts {

    private MadeUpFacts() {
    }

    public static StockFacts facts() {
        return new StockFacts(s -> new Shares(shares(s), LocalDate.now().minusDays(20)),
                s -> new Shorts(shares(s) * (2 + random(s).nextInt(25)) / 100, LocalDate.now().minusDays(16), BigDecimal.valueOf(1 + random(s).nextInt(60), 1)),
                s -> random(s).nextBoolean() ? new Splits(List.of(new Split(LocalDate.now().minusDays(random(s).nextInt(300)), BigDecimal.ONE, BigDecimal.valueOf(20)))) : null,
                MadeUpFacts::dilution);
    }

    private static Random random(String symbol) {
        return new Random(symbol.hashCode() * 31L);
    }

    public static long shares(String symbol) {
        return 1_200_000 + random(symbol).nextInt(18_000_000);
    }

    private static Dilution dilution(String symbol) {
        LocalDate today = LocalDate.now();
        Reason offering = new Reason(Weight.HIGH, "OFFERING", "Made up: sold shares in an offering", today.minusDays(6), null);
        Reason shelf = new Reason(Weight.SOME, "OPEN SHELF", "Made up: registered shares that it can sell at any time", today.minusDays(300), null);
        return new Dilution(switch (Math.floorMod(symbol.hashCode(), 3)) {
            case 0 -> List.of(offering, shelf);
            case 1 -> List.of(shelf);
            default -> List.of();
        });
    }
}
