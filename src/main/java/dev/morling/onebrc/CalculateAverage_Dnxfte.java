package dev.morling.onebrc;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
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
    private static final int CHUNK_SIZE = 2 * 1024 * 1024;
    private static final int MAX_ROW_BYTES = 108; // 100 UTF-8 bytes + ";-99.9\r\n"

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
        var table = new Station[1 << 14]; // 1BRC allows up to 10,000 distinct stations.
        var buffer = ByteBuffer.allocate(chunkSize + MAX_ROW_BYTES);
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
            parse(bytes, first, end, length, table);
        }
        return table;
    }

    private static void parse(byte[] data, int pos, int end, int length, Station[] table) {
        while (pos < end) {
            int start = pos;
            int hash = 0;
            while (data[pos] != ';') {
                hash = 31 * hash + data[pos++];
            }
            Station station = lookup(table, hash, data, start, pos);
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

    private static Station lookup(Station[] table, int hash, byte[] data, int from, int to) {
        int mask = table.length - 1;
        int slot = (hash ^ (hash >>> 16)) & mask;
        for (int probes = 0; probes < table.length; probes++) {
            Station station = table[slot];
            if (station == null) {
                station = new Station(Arrays.copyOfRange(data, from, to));
                table[slot] = station;
                return station;
            }
            if (Arrays.equals(station.name, 0, station.name.length, data, from, to)) {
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
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        long sum;
        long count;

        Station(byte[] name) {
            this.name = name;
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
