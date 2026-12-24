package dev.morling.onebrc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CalculateAverage_DnxfteTest {

    @TempDir
    Path directory;

    private Path input(String rows) throws IOException {
        return Files.writeString(directory.resolve("measurements.txt"), rows);
    }

    @Test
    void emptyFile() throws Exception {
        assertEquals("{}", CalculateAverage_Dnxfte.calculate(input("")));
    }

    @Test
    void separatesCollidingNamesAndRoundsTiesTowardsPositiveInfinity() throws Exception {
        // Swapping the two four-byte halves preserves Long.hashCode.
        Path file = input("""
                BbbbAaaa;-1.3
                AaaaBbbb;1.2
                C;-0.0
                AaaaBbbb;1.3
                BbbbAaaa;-1.2
                C;-0.1
                """);
        assertEquals("{AaaaBbbb=1.2/1.3/1.3, BbbbAaaa=-1.3/-1.2/-1.2, C=-0.1/0.0/0.0}",
                CalculateAverage_Dnxfte.calculate(file));
    }

    @Test
    void comparesTheEntireNameWhenTwoStationsShareTheHashAndLastWords() throws Exception {
        String first = "AaaaBbbb12345678Kyiv";
        String second = "BbbbAaaa12345678Kyiv";
        Path file = input(first + ";1.0\n" + second + ";3.0\n" + first + ";2.0");
        assertEquals("{" + first + "=1.0/1.5/2.0, " + second + "=3.0/3.0/3.0}",
                CalculateAverage_Dnxfte.calculate(file));
    }

    @Test
    void findsSeparatorAtEveryByteOffsetIncludingShortTailsAtEof() throws Exception {
        for (int bytes = 1; bytes <= 17; bytes++) {
            // Ж spans two UTF-8 bytes and straddles a word boundary for lengths 9 and 17.
            String name = bytes == 1 ? "A" : "a".repeat(bytes - 2) + "Ж";
            Path file = input(name + ";-12.0\n" + name + ";1.0");
            assertEquals("{" + name + "=-12.0/-5.5/1.0}",
                    CalculateAverage_Dnxfte.calculate(file, 1, 128), "name length in bytes: " + bytes);
        }
    }

    @Test
    void countsEachRowOnceAcrossChunksWithOrWithoutFinalNewline() throws Exception {
        String station = "Ж".repeat(50); // 100 UTF-8 bytes
        String prefix = "A;0.0\r\n".repeat(17) + "A;18.0\r\n"; // 127 bytes
        String rows = prefix + station + ";-99.9\r\n" + station + ";9.9";
        String expected = "{A=0.0/1.0/18.0, " + station + "=-99.9/-45.0/9.9}";

        for (String ending : new String[] { "", "\r\n" }) {
            Path file = input(rows + ending);
            // Split inside a UTF-8 character, between CR and LF, or exactly at a row boundary.
            for (int chunkSize : new int[] { 128, 234, 235 }) {
                assertEquals(expected, CalculateAverage_Dnxfte.calculate(file, 4, chunkSize),
                        "chunk size " + chunkSize + ", final newline " + !ending.isEmpty());
            }
        }
    }
}
