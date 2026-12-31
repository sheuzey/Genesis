package com.heuzey.genesis.feed;

/**
 * One candle, or the start of one. Prices are in {@link Px} units.
 *
 * @param time   when it began, in seconds since 1970
 * @param traded price times shares over all its trades, for the volume-weighted average price
 */
public record Bar(long time, long open, long high, long low, long close, long volume, long traded) {

    /** For a source that does not say what was traded at which price: the middle of the candle stands in for it. */
    public static Bar of(long time, long open, long high, long low, long close, long volume) {
        return new Bar(time, open, high, low, close, volume, volume * (high + low + close) / 3);
    }

    /** A candle that begins with this trade. */
    public static Bar first(long time, long price, long shares) {
        return new Bar(time, price, price, price, price, shares, price * shares);
    }

    public Bar trade(long price, long shares) {
        return then(first(time, price, shares));
    }

    /** This candle together with the one that follows it. */
    public Bar then(Bar next) {
        return new Bar(time, open, Math.max(high, next.high), Math.min(low, next.low), next.close, volume + next.volume, traded + next.traded);
    }

    /** The same prices with more shares. */
    public Bar with(long moreShares, long moreTraded) {
        return new Bar(time, open, high, low, close, volume + moreShares, traded + moreTraded);
    }

    /**
     * The same shares, but only the prices that another source has for this time as well. If the two have none in common, the
     * other one's.
     */
    public Bar within(Bar other) {
        long top = Math.min(high, other.high);
        long bottom = Math.max(low, other.low);
        if (top == high && bottom == low) {
            return this;
        }
        if (top < bottom) {
            return of(time, other.open, other.high, other.low, other.close, volume);
        }
        return of(time, between(bottom, open, top, other.open), top, bottom, between(bottom, close, top, other.close), volume);
    }

    private static long between(long bottom, long price, long top, long instead) {
        return price >= bottom && price <= top ? price : Math.clamp(instead, bottom, top);
    }

    public Bar at(long newTime) {
        return new Bar(newTime, open, high, low, close, volume, traded);
    }
}
