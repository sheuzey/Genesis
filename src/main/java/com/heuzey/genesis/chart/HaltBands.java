package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Bar;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.Px;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * The prices at which a stock would halt, at the end of each candle. Where the exchanges sent them they are exact. For all
 * other candles they are worked out by the rule of the exchanges (the "Limit Up-Limit Down" plan, sections V and Appendix A):
 * a percentage above and below the reference price, which begins with the opening price and then is the average trade of the
 * last five minutes, but only changes when that is at least 1% away.
 *
 * <p>The average here weighs each price by its shares, because a candle does not have the single trades. On 2026-12-30 that
 * was 0.4% from the result with all trades for half of the minutes, and less than 1.2% for nine out of ten.
 */
final class HaltBands implements Indicators.Calculator {

    /** Up, down, and whether these two are worked out: a dollar if they are, and 0 if the exchanges sent them. */
    static final int VALUES = 3;

    private static final long AVERAGE = 300;
    private static final double STEP = 0.01;
    /** The percentages double for the last 25 minutes, except those of small companies above $3. */
    private static final long LATE = 25 * 60;
    private static final long CHEAP = 3 * Px.DOLLAR;
    private static final long CHEAPEST = 75 * Px.CENT;
    private static final double LARGE_COMPANY = 0.05;
    private static final double SMALL_COMPANY = 0.10;

    private final Timeframe size;
    /** Of today, oldest first. */
    private List<Limits> sent = List.of();
    private int next;

    private long nextDay;
    /** The last price in the regular hours of the day before, and of this day so far. 0 while unknown. */
    private long closeBefore;
    private long last;
    /** How far the bands are from the reference price: a part of it, but at most this much. 0 while unknown. */
    private double part;
    private double most;
    /** 0 before the opening. */
    private double reference;
    private Deque<Bar> recent = new ArrayDeque<>();

    HaltBands(Timeframe size) {
        this.size = size;
    }

    /** Before the first candle, if that is one of today. */
    void closeBefore(long price) {
        last = price;
    }

    /** Goes on with the limits that the exchanges sent for the next candles. */
    void sent(List<Limits> limits) {
        sent = limits;
        next = 0;
    }

    @Override
    public void add(Bar bar, double[] values, int at) {
        Timeframe.Regular regular = size.regular(bar.time());
        if (regular.from() >= regular.to()) {
            return;
        }
        if (bar.time() >= nextDay) {
            begin(bar);
        }
        long end = bar.time() + size.seconds();
        boolean late = end > MarketHours.close(Timeframe.date(bar.time())) - LATE;
        if (reference == 0) {
            reference = regular.from() == 0 ? bar.open() : bar.close();
        }
        last = bar.close();
        double average = average(bar);
        if (Math.abs(average / reference - 1) >= STEP) {
            reference = average;
        }
        while (next < sent.size() && sent.get(next).from() < end) {
            next++;
        }
        Limits exact = next == 0 || sent.get(next - 1).until() <= bar.time() ? null : sent.get(next - 1);
        if (exact != null) {
            reference = middle(exact);
            values[at] = exact.up();
            values[at + 1] = exact.down();
            values[at + 2] = 0;
        } else if (part > 0) {
            double far = Math.min(part * reference, most) * (late && (closeBefore <= CHEAP || part == LARGE_COMPANY) ? 2 : 1);
            values[at] = cents(reference + far);
            values[at + 1] = cents(reference - far);
            values[at + 2] = Px.DOLLAR;
        }
    }

    private void begin(Bar bar) {
        nextDay = Timeframe.midnight(Timeframe.date(bar.time()).plusDays(1));
        closeBefore = last;
        reference = 0;
        recent.clear();
        // The price of the day before decides for the whole day. Nobody says which companies count as large ones, so above $3
        // this can be wrong until the first limits come. They then correct the day from its beginning.
        part = closeBefore == 0 ? 0 : closeBefore > CHEAP ? SMALL_COMPANY : closeBefore >= CHEAPEST ? 0.20 : 0.75;
        most = closeBefore >= CHEAPEST ? Double.POSITIVE_INFINITY : 15 * Px.CENT;
        long lateFrom = MarketHours.close(Timeframe.date(bar.time())) - LATE;
        sent.stream().filter(l -> l.from() < lateFrom).findFirst().ifPresent(this::learn);
    }

    /** Large companies and funds with leverage have other percentages. All are multiples of 5. */
    private void learn(Limits limits) {
        double far = (limits.up() - limits.down()) / 2.0;
        // Both limits are rounded to a cent.
        if (Math.abs(Math.min(part * middle(limits), most) - far) > Px.CENT) {
            part = Math.max(1, Math.round(far / middle(limits) * 20)) / 20.0;
            most = Double.POSITIVE_INFINITY;
        }
    }

    private static double middle(Limits limits) {
        return (limits.up() + limits.down()) / 2.0;
    }

    /** Of the last five minutes, or the closing price of a candle that is longer. */
    private double average(Bar bar) {
        recent.addLast(bar);
        while (recent.getFirst().time() <= bar.time() - AVERAGE) {
            recent.removeFirst();
        }
        long volume = recent.stream().mapToLong(Bar::volume).sum();
        return size.seconds() > AVERAGE || volume == 0 ? bar.close() : (double) recent.stream().mapToLong(Bar::traded).sum() / volume;
    }

    private static double cents(double price) {
        return Math.max(1, Math.round(price / Px.CENT)) * Px.CENT;
    }

    @Override
    public HaltBands copy() {
        HaltBands b = new HaltBands(size);
        b.sent(sent);
        b.nextDay = nextDay;
        b.closeBefore = closeBefore;
        b.last = last;
        b.part = part;
        b.most = most;
        b.reference = reference;
        b.recent = new ArrayDeque<>(recent);
        return b;
    }
}
