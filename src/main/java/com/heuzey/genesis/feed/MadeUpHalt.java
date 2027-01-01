package com.heuzey.genesis.feed;

import java.time.Duration;
import java.time.Instant;

/**
 * Acts out halts, one after the other: a pause at the upper limit, one at the lower limit that gets longer once, and a halt
 * for news. Everything goes faster than in a real market.
 */
final class MadeUpHalt {

    /** In cents. Cheap stocks are halted the most. */
    static final long PRICE = 500;
    private static final Duration PAUSE = Duration.ofSeconds(40);
    /** In seconds. */
    private static final int CALM = 12;
    private static final int RUN = 3;
    /** How far the price strays from the middle, and how fast it comes back, in milliseconds for a cent. */
    private static final int AROUND = 10;
    private static final int STEP = 100;

    private final HaltTracker tracker = new HaltTracker(PAUSE);
    private int scene;
    private long began;
    private int step;
    private long from = PRICE;
    private long limit;

    Halt halt() {
        return tracker.halt();
    }

    /** They do not apply while the stock is halted. */
    FeedEvent.Limits limits(String symbol, Instant now) {
        boolean on = halt() == null || !halt().isOn();
        return new FeedEvent.Limits(symbol, on ? price(PRICE * 11 / 10) : 0, on ? price(PRICE * 9 / 10) : 0, now);
    }

    private static long price(long cents) {
        return cents * 100;
    }

    /**
     * @param ms    how long the market has been open
     * @param cents the price now
     * @param now   the time of day
     * @return the price to go on from
     */
    long next(long ms, long cents, Instant now) {
        double second = (ms - began) / 1000.0;
        if (step == 0) {
            limit = switch (scene) {
                case 0 -> PRICE * 11 / 10;
                case 1 -> PRICE * 9 / 10;
                default -> PRICE;
            };
            tracker.limits(price(PRICE * 11 / 10), price(PRICE * 9 / 10));
            from = cents;
            step = 1;
        }
        if (step == 1) {
            if (second < CALM + RUN) {
                // Back to the middle after the last halt, then toward the limit.
                return second < CALM ? cents + (ms % STEP == 0 && Math.abs(PRICE - cents) > AROUND ? Long.signum(PRICE - cents) : 0)
                        : Math.round(PRICE + (limit - PRICE) * (second - CALM) / RUN);
            }
            if (scene < 2) {
                tracker.reference(price(limit), now);
            }
            tracker.halted(scene < 2 ? "Volatility pause" : "News pending", scene < 2, now);
            step = 2;
            return limit;
        }
        double halted = second - CALM - RUN;
        if (step == 2 && halted > (scene == 2 ? 15 : PAUSE.toSeconds())) {
            step = 3;
            if (scene == 1) {
                tracker.reference(price(limit), now);
            } else if (scene == 2) {
                tracker.quoting("", now);
            }
        }
        if (step == 3 && halted > switch (scene) {
            case 0 -> PAUSE.toSeconds() + 2;
            case 1 -> 2 * PAUSE.toSeconds();
            default -> 25;
        }) {
            tracker.trading(now);
            step = 0;
            began = ms;
            scene = (scene + 1) % 3;
            return limit + (limit - PRICE) / 5 + (limit == PRICE ? 20 : 0);
        }
        return cents;
    }
}
