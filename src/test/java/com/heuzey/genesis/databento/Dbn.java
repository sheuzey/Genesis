package com.heuzey.genesis.databento;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** Writes records as Databento does, for tests. */
final class Dbn {

    static final int NYSE = 122;
    static final int ARCA = 123;
    static final int NASDAQ = 124;
    static final int MARKET = 134;
    private static final long NONE = Long.MAX_VALUE;

    private Dbn() {
    }

    static byte[] header() {
        ByteBuffer b = ByteBuffer.allocate(108).order(ByteOrder.LITTLE_ENDIAN);
        b.put("DBN".getBytes(StandardCharsets.US_ASCII)).put((byte) 3).putInt(100).put("EQUS.SIP".getBytes(StandardCharsets.US_ASCII));
        return b.array();
    }

    private static ByteBuffer record(int length, int type, int publisher, Instant at) {
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN).put((byte) (length / 4)).put((byte) type).putShort((short) publisher)
                .putInt(4711).putLong(nanos(at));
    }

    static long nanos(Instant at) {
        return at.getEpochSecond() * 1_000_000_000L + at.getNano();
    }

    private static long price(String price) {
        return price == null ? NONE : new BigDecimal(price).movePointRight(9).longValueExact();
    }

    /** @param conditions up to four of Databento's numbers for them */
    static byte[] trade(int publisher, Instant at, String price, int shares, int... conditions) {
        int all = 0;
        for (int i = 0; i < conditions.length; i++) {
            all |= conditions[i] << 8 * i;
        }
        return record(48, DbnRecord.TRADE, publisher, at).putLong(price(price)).putInt(shares).put((byte) 'T').put((byte) 'N').put((byte) 0).put((byte) 0)
                .putLong(nanos(at)).putInt(0).putInt(all).array();
    }

    /** @param type one of the four kinds of quotes in {@link DbnRecord} */
    static byte[] quote(int type, int publisher, Instant at, String bid, int bidSize, String ask, int askSize, int condition) {
        ByteBuffer b = record(80, type, publisher, at).putLong(NONE).putInt(0).put((byte) 'A').put((byte) 'N').put((byte) 0).put((byte) 0)
                .putLong(nanos(at)).putInt(0).putInt(0).putLong(price(bid)).putLong(price(ask)).putInt(bidSize).putInt(askSize);
        // The quote of the whole market names the two exchanges here.
        boolean market = type == DbnRecord.MARKET_QUOTE;
        return b.putInt(market ? NYSE : condition).putInt(market ? ARCA : condition).array();
    }

    static byte[] status(int publisher, Instant at, int action, int reason) {
        return record(40, DbnRecord.STATUS, publisher, at).putLong(nanos(at)).putShort((short) action).putShort((short) reason).array();
    }

    static byte[] statistic(Instant at, int type, String price) {
        return record(80, DbnRecord.STATISTIC, MARKET, at).putLong(nanos(at)).putLong(-1).putLong(price(price)).putLong(NONE).putInt(0).putInt(0)
                .putShort((short) type).array();
    }

    static byte[] system(int code) {
        ByteBuffer b = record(320, DbnRecord.SYSTEM, 0, Instant.now());
        return b.put(319, (byte) code).array();
    }

    static byte[] error(int code, String text) {
        ByteBuffer b = record(320, DbnRecord.ERROR, 0, Instant.now()).put(text.getBytes(StandardCharsets.US_ASCII));
        return b.put(318, (byte) code).put(319, (byte) 1).array();
    }

    static byte[] all(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
