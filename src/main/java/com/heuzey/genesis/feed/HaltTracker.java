package com.heuzey.genesis.feed;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts the messages about the halts of one stock together. They come one by one: the price limits while it trades, that
 * it halted and why, and the reference price of the reopening auction. One thread writes, and any may read {@link #halt}.
 *
 * <p>After a volatility pause a stock can only reopen within a range. On the side of the limit that caused the pause it
 * ends 5% beyond that limit, or 15 cents for stocks up to $3, and on the other side at the other limit. If the auction
 * finds no price in there, the pause goes on for as long again, and the range gets wider on the side with more orders.
 * Nobody says which side that is. From the second time on, it reopens as soon as there is a price, without waiting.
 */
public final class HaltTracker {

    /** How long a volatility pause takes. */
    public static final Duration PAUSE = Duration.ofMinutes(5);
    private static final long CHEAP = 3 * Px.DOLLAR;
    private static final long CHEAP_STEP = 1_500;
    /** Trades from before the halt may be reported this much later without saying so. */
    private static final Duration LATE = Duration.ofSeconds(10);

    private final Duration pause;
    private volatile Halt halt;
    /** The newest limits. They are withdrawn during a pause, so then these are the ones from before. */
    private long up;
    private long down;
    /** Of the reopening auction, or 0. */
    private long reference;
    private Instant referenceAt = Instant.EPOCH;
    /** The range for the reopening, if the exchange sent it, or 0. */
    private long high;
    private long low;

    public HaltTracker() {
        this(PAUSE);
    }

    HaltTracker(Duration pause) {
        this.pause = pause;
    }

    /** Null as long as nothing was said about it. */
    public Halt halt() {
        return halt;
    }

    private boolean isOn() {
        return halt != null && halt.isOn();
    }

    /** All of these return whether {@link #halt} changed. */
    public boolean halted(String reason, boolean volatility, Instant at) {
        if (isOn() && !volatility && reason.isEmpty()) {
            // Some exchanges repeat a halt every five seconds until it ends, but only say why the first time.
            return false;
        }
        boolean goesOn = isOn() && halt.volatility() == volatility;
        if (!goesOn && Duration.between(referenceAt, at).abs().compareTo(pause.dividedBy(5)) > 0) {
            // From an earlier pause. The one for this pause can come just before it.
            forgetAuction();
        }
        Instant since = goesOn && halt.since() != null ? halt.since() : at;
        return change(new Halt(Halt.Phase.HALTED, reason, volatility, since, !volatility ? null : goesOn ? halt.earliest() : at.plus(pause),
                goesOn ? halt.extensions() : 0, volatility || high > 0 ? levels() : List.of(), high > 0));
    }

    /** Orders come in for the reopening. After a volatility pause that is so from the start. */
    public boolean quoting(String reason, Instant at) {
        return change(isOn() ? new Halt(Halt.Phase.QUOTING, halt.reason(), halt.volatility(), halt.since(), halt.earliest(), halt.extensions(), halt.levels(), halt.exact())
                : new Halt(Halt.Phase.QUOTING, reason, false, at, null, 0, List.of()));
    }

    public boolean trading(Instant at) {
        if (!isOn()) {
            return false;
        }
        // The next pause can begin within seconds, with other prices.
        forgetAuction();
        return change(Halt.trading(at));
    }

    private void forgetAuction() {
        reference = 0;
        high = 0;
        low = 0;
    }

    /** A trade proves that a halt is over, if the message about that was missed. */
    public boolean traded(Instant at) {
        return isOn() && halt.since() != null && at.isAfter(halt.since().plus(LATE)) && trading(at);
    }

    /** @param newUp 0 if there is no limit any more */
    public boolean limits(long newUp, long newDown) {
        if (newUp <= 0 || newDown <= 0 || isOn() && up > 0) {
            return false;
        }
        up = newUp;
        down = newDown;
        return isOn() && halt.volatility() && change(with(halt.earliest(), halt.extensions()));
    }

    /** The reference price of the reopening auction. It comes when a pause begins, and again each time it gets longer. */
    public boolean reference(long price, Instant at) {
        boolean again = reference > 0 && Duration.between(referenceAt, at).compareTo(pause.dividedBy(2)) > 0;
        if (reference == 0 || !isOn()) {
            reference = price;
        }
        referenceAt = at;
        if (!isOn() || !halt.volatility()) {
            return false;
        }
        if (!again) {
            return change(with(halt.earliest(), halt.extensions()));
        }
        return change(with(halt.extensions() == 0 ? at.plus(pause) : at, halt.extensions() + 1));
    }

    /**
     * The range for the reopening as the exchange sent it, so nothing has to be worked out. It comes when a pause begins, and
     * again, wider, each time it gets longer.
     */
    public boolean collar(long newReference, long newLow, long newHigh, Instant at) {
        boolean again = high > 0 && Duration.between(referenceAt, at).compareTo(pause.dividedBy(2)) > 0;
        reference = newReference;
        low = newLow;
        high = newHigh;
        referenceAt = at;
        if (!isOn()) {
            return false;
        }
        boolean longer = again && halt.volatility();
        return change(with(!longer ? halt.earliest() : halt.extensions() == 0 ? at.plus(pause) : at, halt.extensions() + (longer ? 1 : 0)));
    }

    private Halt with(Instant earliest, int extensions) {
        return new Halt(halt.phase(), halt.reason(), halt.volatility(), halt.since(), earliest, extensions, levels(), high > 0);
    }

    private boolean change(Halt next) {
        boolean isNew = !next.equals(halt);
        halt = next;
        return isNew;
    }

    private List<Halt.Level> levels() {
        List<Halt.Level> levels = new ArrayList<>();
        boolean limits = up > 0;
        boolean fromUp = limits && reference == up;
        boolean fromDown = limits && reference == down;
        if (high > 0) {
            levels.add(new Halt.Level(Halt.Mark.REOPEN_HIGH, high));
            levels.add(new Halt.Level(Halt.Mark.REOPEN_LOW, low));
        } else if (fromUp || fromDown) {
            levels.add(new Halt.Level(Halt.Mark.REOPEN_HIGH, fromUp ? beyond(up, 1) : up));
            levels.add(new Halt.Level(Halt.Mark.REOPEN_LOW, fromUp ? down : beyond(down, -1)));
        } else if (limits) {
            levels.add(new Halt.Level(Halt.Mark.LIMIT_UP, up));
            levels.add(new Halt.Level(Halt.Mark.LIMIT_DOWN, down));
        }
        if (reference > 0) {
            levels.add(new Halt.Level(Halt.Mark.REFERENCE, reference));
        }
        return levels;
    }

    private static long beyond(long limit, int way) {
        long tick = Px.tick(limit);
        long step = limit <= CHEAP ? CHEAP_STEP : limit / 20;
        return Math.max(tick, Math.floorDiv(limit + way * step + tick / 2, tick) * tick);
    }
}
