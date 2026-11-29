package dev.mujobots.recording;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assertions.*;

class NpzWriterTest {
    @TempDir Path temporary;

    static void fixture(Path path) throws Exception {
        double[][] doubles = {{1.25, -2.5}, {0, Math.PI}};
        float[][] floats = {{.5f, -1}, {2, 3.25f}};
        long[][] longs = {{0, (1L << 54) + 1}, {-7, Long.MAX_VALUE}};
        try (NpzWriter writer = new NpzWriter(path)) {
            writer.doubles("doubles", 2, 2, i -> doubles[i]);
            writer.floats("floats", 2, 2, i -> floats[i]);
            writer.longs("longs", 2, 2, i -> longs[i]);
            writer.doubles("empty", 0, 3, i -> { throw new AssertionError("No rows"); });
            writer.strings("names", new String[]{"z", "\uE000", "\uD800\uDC00"});
        }
    }

    @Test void writesNpyHeadersAndLittleEndianMatrices() throws Exception {
        Path path = temporary.resolve("roundtrip.npz"); fixture(path);
        try (ZipFile zip = new ZipFile(path.toFile())) {
            assertEquals(5, zip.size());
            byte[] data = zip.getInputStream(zip.getEntry("doubles.npy")).readAllBytes();
            assertArrayEquals(new byte[]{(byte) 0x93, 'N', 'U', 'M', 'P', 'Y', 1, 0}, java.util.Arrays.copyOf(data, 8));
            int headerSize = (data[8] & 255) | (data[9] & 255) << 8;
            assertEquals(0, (10 + headerSize) % 64);
            String header = new String(data, 10, headerSize, StandardCharsets.US_ASCII);
            assertTrue(header.contains("'<f8'")); assertTrue(header.contains("(2, 2)")); assertTrue(header.endsWith("\n"));
            ByteBuffer payload = ByteBuffer.wrap(data, 10 + headerSize, 32).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(1.25, payload.getDouble()); assertEquals(-2.5, payload.getDouble());
            assertEquals(0, payload.getDouble()); assertEquals(Math.PI, payload.getDouble());
        }
    }

    @Test void committedFixtureMatchesWriter() throws Exception {
        Path generated = temporary.resolve("fixture.npz"); fixture(generated);
        try (ZipFile expected = new ZipFile(Path.of("src/test/resources/npz-writer-fixture.npz").toFile());
             ZipFile actual = new ZipFile(generated.toFile())) {
            for (var entries = actual.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                assertArrayEquals(expected.getInputStream(expected.getEntry(entry.getName())).readAllBytes(),
                    actual.getInputStream(entry).readAllBytes(), entry.getName());
            }
        }
    }

    @Test void rejectsInvalidMatrixOrRowWidth() throws Exception {
        try (NpzWriter writer = new NpzWriter(temporary.resolve("invalid.npz"))) {
            assertThrows(IllegalArgumentException.class, () -> writer.doubles("../bad", 1, 1, i -> new double[1]));
            assertThrows(IllegalArgumentException.class, () -> writer.doubles("bad", 1, 2, i -> new double[1]));
        }
    }
}
