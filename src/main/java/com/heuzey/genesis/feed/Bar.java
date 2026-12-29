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

    public Bar at(long newTime) {
        return new Bar(newTime, open, high, low, close, volume, traded);
    }
}
