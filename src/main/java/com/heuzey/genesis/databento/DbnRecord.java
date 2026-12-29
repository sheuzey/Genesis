package com.heuzey.genesis.databento;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * One of Databento's records, read where it lies among the received bytes. {@link DbnReader} moves the same object on to
 * the next one, so nothing may keep it. The layouts are those of DBN version 3, from Databento's open-source library.
 */
final class DbnRecord {

    // What a record can be.
    static final int TRADE = 0x00;
    /** A new best quote of one exchange. */
    static final int VENUE_QUOTE = 0x01;
    static final int STATUS = 0x12;
    static final int ERROR = 0x15;
    static final int SYSTEM = 0x17;
    static final int STATISTIC = 0x18;
    /** A new best quote of the whole market. */
    static final int MARKET_QUOTE = 0xB1;
    /** The best quote of one exchange at the end of a second or minute. */
    static final int VENUE_SECOND = 0xC3;
    static final int VENUE_MINUTE = 0xC4;

    private static final long NO_PRICE = Long.MAX_VALUE;
    /** Databento counts in billionths of a dollar. */
    private static final long PER_UNIT = 100_000;
    private static final int LENGTH_STEP = 4;

    private ByteBuffer data;
    private int start;

    void moveTo(ByteBuffer newData, int newStart) {
        data = newData;
        start = newStart;
    }

    int length() {
        return length(data, start);
    }

    static int length(ByteBuffer data, int start) {
        return (data.get(start) & 0xFF) * LENGTH_STEP;
    }

    int type() {
        return u8(1);
    }

    /** Among the quotes also stand the trades, each with the quote from before it. They come as trades already. */
    boolean isTradeAmongQuotes() {
        return (type() == VENUE_QUOTE || type() == MARKET_QUOTE) && u8(28) == 'T';
    }

    /** Which exchange it is about, or which of the two official feeds. */
    int publisher() {
        return u16(2);
    }

    /** When it happened, by the exchange's clock. */
    Instant happened() {
        return time(8);
    }

    int u8(int at) {
        return data.get(start + at) & 0xFF;
    }

    int u16(int at) {
        return data.getShort(start + at) & 0xFFFF;
    }

    long u32(int at) {
        return data.getInt(start + at) & 0xFFFFFFFFL;
    }

    int i32(int at) {
        return data.getInt(start + at);
    }

    long i64(int at) {
        return data.getLong(start + at);
    }

    Instant time(int at) {
        long nanos = i64(at);
        return Instant.ofEpochSecond(Math.floorDiv(nanos, 1_000_000_000L), Math.floorMod(nanos, 1_000_000_000L));
    }

    /** In billionths of a dollar, or 0 if there is none. */
    long price(int at) {
        long price = i64(at);
        return price == NO_PRICE || price < 0 ? 0 : price;
    }

    /** In {@link com.heuzey.genesis.feed.Px} units, or 0 if there is none. */
    long px(int at) {
        return Math.floorDiv(price(at) + PER_UNIT / 2, PER_UNIT);
    }

    String text(int at, int longest) {
        byte[] bytes = new byte[longest];
        data.get(start + at, bytes);
        int end = 0;
        while (end < longest && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
}
