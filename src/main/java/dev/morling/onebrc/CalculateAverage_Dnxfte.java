package dev.morling.onebrc;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

public class CalculateAverage_Dnxfte {
    private static final int CHUNK_SIZE = 4 * 1024 * 1024;
    private static final int MAX_ROW_BYTES = 108; // 100 UTF-8 bytes + ";-99.9\r\n"
    private static final int TABLE_BITS = 14; // 16,384 slots for up to 10,000 stations.
    private static final long SEMICOLONS = 0x3B3B3B3B3B3B3B3BL;
    private static final long ONES = 0x0101010101010101L;
    private static final long HIGH_BITS = 0x8080808080808080L;

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length == 0 ? "measurements.txt" : args[0]);
        System.out.println(calculate(file));
    }

    static String calculate(Path file) throws Exception {
        return calculate(file, Runtime.getRuntime().availableProcessors(), CHUNK_SIZE);
    }

    static String calculate(Path file, int workers, int chunkSize) throws Exception {
        var totals = new TreeMap<String, Station>();
        try (var channel = FileChannel.open(file)) {
            long size = channel.size();
            if (size == 0) {
                return "{}";
            }
            int threads = (int) Math.min(workers, (size + chunkSize - 1) / chunkSize);
            var nextChunk = new AtomicLong();
            try (var pool = Executors.newFixedThreadPool(threads)) {
                var results = new ArrayList<Future<Station[]>>();
                for (int i = 0; i < threads; i++) {
                    results.add(pool.submit(() -> process(channel, size, nextChunk, chunkSize)));
                }
                for (var result : results) {
                    for (Station station : result.get()) {
                        if (station != null) {
                            String name = new String(station.name, StandardCharsets.UTF_8);
                            totals.merge(name, station, Station::merge);
                        }
                    }
                }
            }
        }
        return totals.toString();
    }

    private static Station[] process(FileChannel channel, long size, AtomicLong nextChunk, int chunkSize)
            throws IOException {
        var table = new Station[1 << TABLE_BITS];
        var buffer = ByteBuffer.allocate(chunkSize + MAX_ROW_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (long offset = nextChunk.getAndAdd(chunkSize); offset < size; offset = nextChunk.getAndAdd(chunkSize)) {
            // A chunk owns rows whose first byte is in [offset, offset + chunkSize).
            // Read the preceding byte and enough extra bytes to finish the last row.
            long start = Math.max(0, offset - 1);
            int length = (int) Math.min(size - start, buffer.capacity());
            buffer.clear().limit(length);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, start + buffer.position()) < 0) {
                    throw new EOFException("Input file truncated at byte " + (start + buffer.position()));
                }
            }

            byte[] bytes = buffer.array();
            int first = 0;
            if (offset > 0) {
                while (first < length && bytes[first++] != '\n') {
                    // The previous chunk owns this row.
                }
            }
            int end = (int) Math.min(length, offset + chunkSize - start);
            parse(buffer, first, end, table);
        }
        return table;
    }

    private static void parse(ByteBuffer buffer, int pos, int end, Station[] table) {
        byte[] data = buffer.array();
        int length = buffer.limit();
        while (pos < end) {
            int start = pos;
            int hash = 0;
            long lastFullWord = 0;
            long tail;
            while (true) {
                long word = pos <= length - Long.BYTES ? buffer.getLong(pos) : readTail(buffer, pos);
                long matches = semicolonMask(word);
                if (matches != 0) {
                    int count = Long.numberOfTrailingZeros(matches) / Byte.SIZE;
                    // Exclude the delimiter, temperature and any bytes from the next row.
                    tail = word & ((1L << (count * Byte.SIZE)) - 1);
                    hash = 31 * hash + Long.hashCode(tail);
                    pos += count;
                    break;
                }
                lastFullWord = word;
                hash = 31 * hash + Long.hashCode(word);
                pos += Long.BYTES;
            }
            Station station = lookup(table, hash, lastFullWord, tail, data, start, pos);
            pos++;

            // Temperatures have one or two digits before the point and exactly one after.
            boolean negative = data[pos] == '-';
            if (negative) {
                pos++;
            }
            int degrees = data[pos++] - '0';
            if (data[pos] != '.') {
                degrees = degrees * 10 + data[pos++] - '0';
            }
            pos++;
            int tenths = degrees * 10 + data[pos++] - '0';
            station.add(negative ? -tenths : tenths);
            if (pos < length && data[pos] == '\r') {
                pos++;
            }
            pos++; // LF, or the end of an unterminated final row
        }
    }

    private static long semicolonMask(long word) {
        // SWAR: XOR turns ';' into zero. In little-endian order the lowest set
        // bit of the mask marks the first match, even if subtraction borrows.
        long x = word ^ SEMICOLONS;
        return (x - ONES) & ~x & HIGH_BITS;
    }

    private static long readTail(ByteBuffer buffer, int pos) {
        // Zero-pad a short final word without reading stale bytes from a previous chunk.
        if (pos >= buffer.limit()) {
            throw new IllegalArgumentException("Missing ';' after station name");
        }
        long word = 0;
        for (int i = buffer.limit() - 1; i >= pos; i--) {
            word = (word << Byte.SIZE) | Byte.toUnsignedLong(buffer.get(i));
        }
        return word;
    }

    private static Station lookup(Station[] table, int hash, long lastFullWord, long tail,
            byte[] data, int from, int to) {
        int mask = table.length - 1;
        // Multiplicative hashing spreads names with shared prefixes across the table.
        int slot = (hash * 0x9E3779B9) >>> (Integer.SIZE - TABLE_BITS);
        for (int probes = 0; probes < table.length; probes++) {
            Station station = table[slot];
            if (station == null) {
                station = new Station(Arrays.copyOfRange(data, from, to), lastFullWord, tail);
                table[slot] = station;
                return station;
            }
            if (station.matches(data, from, to, lastFullWord, tail)) {
                return station;
            }
            slot = (slot + 1) & mask;
        }
        throw new IllegalArgumentException("Too many distinct stations for a 1BRC input");
    }

    private static double round(double sum, double count) {
        final var value = (Math.round(sum * 10.0) / 10.0) / count;
        return Math.round(value * 10.0) / 10.0;
    }

    private static final class Station {
        final byte[] name;
        final long lastFullWord;
        final long tail;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        long sum;
        long count;

        Station(byte[] name, long lastFullWord, long tail) {
            this.name = name;
            this.lastFullWord = lastFullWord;
            this.tail = tail;
        }

        boolean matches(byte[] data, int from, int to, long word, long remainder) {
            if (name.length != to - from || lastFullWord != word || tail != remainder) {
                return false;
            }
            // The last full word and the partial word cover the entire name up to 15 bytes.
            return name.length < 2 * Long.BYTES || Arrays.equals(name, 0, name.length, data, from, to);
        }

        void add(int tenths) {
            min = Math.min(min, tenths);
            max = Math.max(max, tenths);
            sum += tenths;
            count++;
        }

        Station merge(Station other) {
            min = Math.min(min, other.min);
            max = Math.max(max, other.max);
            sum += other.sum;
            count += other.count;
            return this;
        }

        @Override
        public String toString() {
            return min / 10.0 + "/" + round(sum / 10.0, count) + "/" + max / 10.0;
        }
    }
}
