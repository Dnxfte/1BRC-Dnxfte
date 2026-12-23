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
        // Aa and BB have the same Java string hash.
        Path file = input("""
                BB;-1.3
                Aa;1.2
                C;-0.0
                Aa;1.3
                BB;-1.2
                C;-0.1
                """);
        assertEquals("{Aa=1.2/1.3/1.3, BB=-1.3/-1.2/-1.2, C=-0.1/0.0/0.0}",
                CalculateAverage_Dnxfte.calculate(file));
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
