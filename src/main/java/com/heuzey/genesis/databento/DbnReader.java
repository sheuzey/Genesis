package com.heuzey.genesis.databento;

import com.heuzey.genesis.net.Arrival;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Reads Databento's binary format (DBN), from the live stream or from a download. Used on one thread at a time. */
final class DbnReader {

    /** The header of a download lists its symbols, so it can be long. This is far more than one stock needs. */
    private static final int LONGEST_HEADER = 1 << 20;
    private static final int LONGEST_LINE = 4096;
    private static final int SHORTEST_RECORD = 16;
    private static final int LONGEST_RECORD = 255 * 4;

    private final InputStream in;
    private final byte[] bytes = new byte[1 << 18];
    private final ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    private final DbnRecord record = new DbnRecord();
    private int from;
    private int to;
    private Arrival arrival = Arrival.now();

    DbnReader(InputStream in) {
        this.in = in;
    }

    /** When the newest bytes arrived. */
    Arrival arrival() {
        return arrival;
    }

    /** One line of the text that comes before the records. */
    String line() throws IOException {
        for (int n = 0; n < LONGEST_LINE; n++) {
            if (!has(n + 1)) {
                throw new EOFException("Databento closed the connection");
            }
            if (bytes[from + n] == '\n') {
                String line = new String(bytes, from, n, StandardCharsets.UTF_8);
                from += n + 1;
                return line;
            }
        }
        throw new IOException("Databento's answer is not one that Genesis knows");
    }

    /** Skips the description in front of the records. */
    void header() throws IOException {
        if (!has(8)) {
            throw new EOFException("Databento closed the connection");
        }
        int version = bytes[from + 3];
        int length = data.getInt(from + 4);
        if (bytes[from] != 'D' || bytes[from + 1] != 'B' || bytes[from + 2] != 'N' || length < 0 || length > LONGEST_HEADER) {
            throw new IOException("Databento's data is not in the format that Genesis knows");
        }
        if (version < 2 || version > 3) {
            throw new IOException("Databento's data is in version " + version + " of its format, and Genesis knows 2 and 3");
        }
        from += 8;
        for (int left = length; left > 0; ) {
            if (!has(1)) {
                throw new EOFException("Databento closed the connection");
            }
            int step = Math.min(left, to - from);
            from += step;
            left -= step;
        }
    }

    /** The next record, or null at the end. It is only good until the next call. */
    DbnRecord next() throws IOException {
        if (!has(1)) {
            return null;
        }
        int length = DbnRecord.length(data, from);
        if (length < SHORTEST_RECORD) {
            throw new IOException("Databento's data is damaged");
        }
        if (!has(length)) {
            throw new EOFException("Databento's data ends within a record");
        }
        record.moveTo(data, from);
        from += length;
        return record;
    }

    /** Reads on until there are this many bytes. False if the data ends before. */
    private boolean has(int count) throws IOException {
        while (to - from < count) {
            if (bytes.length - from < Math.max(count, LONGEST_RECORD)) {
                System.arraycopy(bytes, from, bytes, 0, to - from);
                to -= from;
                from = 0;
            }
            int read = in.read(bytes, to, bytes.length - to);
            if (read < 0) {
                return false;
            }
            arrival = Arrival.now();
            to += read;
        }
        return true;
    }
}
