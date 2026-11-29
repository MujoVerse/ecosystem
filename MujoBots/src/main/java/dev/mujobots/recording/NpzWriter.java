package dev.mujobots.recording;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.IntFunction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Dependency-free NPZ: ZIP entries containing C-order, little-endian NPY v1.0 matrices. */
public final class NpzWriter implements Closeable {
    private final ZipOutputStream zip;

    public NpzWriter(Path path) throws IOException {
        zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(path)));
    }

    public void doubles(String name, int rows, int columns, IntFunction<double[]> values) throws IOException {
        matrix(name, rows, columns, "<f8", 8, row -> {
            double[] data = values.apply(row);
            if (data.length != columns) throw new IllegalArgumentException("Wrong row width: " + name);
            ByteBuffer bytes = ByteBuffer.allocate(columns * 8).order(ByteOrder.LITTLE_ENDIAN);
            for (double value : data) bytes.putDouble(value);
            return bytes.array();
        });
    }

    public void floats(String name, int rows, int columns, IntFunction<float[]> values) throws IOException {
        matrix(name, rows, columns, "<f4", 4, row -> {
            float[] data = values.apply(row);
            if (data.length != columns) throw new IllegalArgumentException("Wrong row width: " + name);
            ByteBuffer bytes = ByteBuffer.allocate(columns * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (float value : data) bytes.putFloat(value);
            return bytes.array();
        });
    }

    public void longs(String name, int rows, int columns, IntFunction<long[]> values) throws IOException {
        matrix(name, rows, columns, "<i8", 8, row -> {
            long[] data = values.apply(row);
            if (data.length != columns) throw new IllegalArgumentException("Wrong row width: " + name);
            ByteBuffer bytes = ByteBuffer.allocate(columns * 8).order(ByteOrder.LITTLE_ENDIAN);
            for (long value : data) bytes.putLong(value);
            return bytes.array();
        });
    }

    /** One-dimensional fixed-width NumPy Unicode vector: UTF-32 little-endian, no pickle. */
    public void strings(String name, String[] values) throws IOException {
        int width = unicodeWidth(values);
        header(name, "<U" + width, values.length + ",");
        for (String value : values) {
            ByteBuffer bytes = ByteBuffer.allocate(width * 4).order(ByteOrder.LITTLE_ENDIAN);
            value.codePoints().forEach(bytes::putInt);
            zip.write(bytes.array());
        }
        zip.closeEntry();
    }

    public static int unicodeWidth(String[] values) {
        return Math.max(1, java.util.Arrays.stream(values).mapToInt(s -> s.codePointCount(0, s.length())).max().orElse(0));
    }

    private void matrix(String name, int rows, int columns, String dtype, int width,
                        IntFunction<byte[]> values) throws IOException {
        if (rows < 0 || columns < 0)
            throw new IllegalArgumentException("Invalid matrix: " + name);
        Math.multiplyExact(columns, width);
        header(name, dtype, rows + ", " + columns);
        for (int row = 0; row < rows; row++) zip.write(values.apply(row));
        zip.closeEntry();
    }

    private void header(String name, String dtype, String shape) throws IOException {
        if (!name.matches("[A-Za-z][A-Za-z0-9_]*")) throw new IllegalArgumentException("Invalid array: " + name);
        String header = "{'descr': '" + dtype + "', 'fortran_order': False, 'shape': (" + shape + "), }";
        // NPY v1: magic(6), version(2), uint16 header length(2), ASCII header ending in LF.
        int padding = (64 - (10 + header.length() + 1) % 64) % 64;
        byte[] description = (header + " ".repeat(padding) + "\n").getBytes(StandardCharsets.US_ASCII);
        zip.putNextEntry(new ZipEntry(name + ".npy"));
        zip.write(new byte[]{(byte) 0x93, 'N', 'U', 'M', 'P', 'Y', 1, 0,
            (byte) description.length, (byte) (description.length >>> 8)});
        zip.write(description);
    }

    @Override public void close() throws IOException { zip.close(); }
}
