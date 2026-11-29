package dev.mujobots.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reader for MujoBots RVM1 meshes (see scripts/export-exhibit.py and export-g1-visuals.py). */
final class RvMesh {
    private RvMesh() {}

    /** Classpath resource to a de-indexed triangle list: 6 floats (position, normal) per corner. */
    static float[] corners(String classpathResource) throws IOException {
        try (InputStream input = dev.mujobots.pack.RobotPacks.resource(classpathResource)) {
            if (input == null) throw new IOException("Missing robot mesh " + classpathResource);
            return corners(input.readAllBytes(), classpathResource);
        }
    }

    /** Like {@link #corners(String)} but 8 floats per corner: position, normal, uv. */
    static float[] texturedCorners(String classpathResource) throws IOException {
        try (InputStream input = dev.mujobots.pack.RobotPacks.resource(classpathResource)) {
            if (input == null) throw new IOException("Missing robot mesh " + classpathResource);
            return read(input.readAllBytes(), classpathResource, 8);
        }
    }

    static float[] corners(byte[] bytes, String name) throws IOException { return read(bytes, name, 6); }

    private static float[] read(byte[] bytes, String name, int width) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (data.getInt() != 0x314D5652 || data.getInt() != 1) throw new IOException("Unsupported mesh format " + name);
        int count = data.getInt(), indexCount = data.getInt();
        if (indexCount % 3 != 0) throw new IOException("Mesh is not a triangle list " + name);
        float[] values = new float[count * 8];
        for (int i = 0; i < values.length; i++) values[i] = data.getFloat();
        float[] corners = new float[indexCount * width];
        for (int i = 0; i < indexCount; i++) {
            int index = data.getInt();
            if (index < 0 || index >= count) throw new IOException("Mesh index out of range " + name);
            System.arraycopy(values, index * 8, corners, i * width, width);
        }
        return corners;
    }
}
