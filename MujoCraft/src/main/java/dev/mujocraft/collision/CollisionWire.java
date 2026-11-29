package dev.mujocraft.collision;

import dev.mujocraft.physics.ColliderGeometry;
import net.minecraft.util.math.Vec3d;
import java.io.*;
import java.util.ArrayList;
import java.util.List;

/** Bounded, versioned shape definitions are sent on rebuild; pose frames contain no mesh data. */
public final class CollisionWire {
    public static final int MAX_BYTES = 32*1024*1024, MAX_GEOMETRY = 65536, MAX_VERTICES = 1_000_000;
    public record Definition(Vec3d anchor, List<ColliderGeometry> geometry, double[] poses) {}
    private CollisionWire() {}
    public static byte[] definition(EntityCollisions collisions) {
        return definition(collisions.anchor(), collisions.geometry(), collisions.poses());
    }
    public static byte[] definition(Vec3d anchor, List<ColliderGeometry> geometry, double[] poses) {
        return encode(out -> {
            out.writeInt(2);
            out.writeDouble(anchor.x); out.writeDouble(anchor.y); out.writeDouble(anchor.z);
            out.writeInt(geometry.size());
            for (ColliderGeometry item : geometry) {
                out.writeInt(item.id()); out.writeInt(item.body()); out.writeInt(item.type());
                out.writeUTF(item.key());
                out.writeDouble(item.x()); out.writeDouble(item.y()); out.writeDouble(item.z());
                float[] vertices = item.vertices();
                out.writeInt(vertices.length);
                for (float vertex : vertices) out.writeFloat(vertex);
            }
            writePoses(out, poses);
        });
    }
    public static Definition definition(byte[] bytes) {
        try (var in = input(bytes)) {
            if (in.readInt() != 2) throw new IOException("Unknown collision wire version");
            Vec3d anchor = new Vec3d(finite(in.readDouble()), finite(in.readDouble()), finite(in.readDouble()));
            int count = count(in.readInt(), MAX_GEOMETRY);
            List<ColliderGeometry> geometry = new ArrayList<>(count);
            java.util.Set<Integer> ids = new java.util.HashSet<>();
            java.util.Set<String> keys = new java.util.HashSet<>();
            for (int i = 0; i < count; i++) {
                int id = in.readInt(), body = in.readInt(), type = in.readInt();
                String key = in.readUTF();
                double x = finite(in.readDouble()), y = finite(in.readDouble()), z = finite(in.readDouble());
                int size = count(in.readInt(), MAX_VERTICES*3);
                if (size*4L > in.available()) throw new IOException("Truncated collision hull");
                float[] vertices = new float[size];
                for (int j = 0; j < size; j++) vertices[j] = (float) finite(in.readFloat());
                if (!ids.add(id) || !keys.add(key)) throw new IOException("Duplicate collision geometry");
                geometry.add(new ColliderGeometry(id, body, type, x, y, z, vertices,key));
            }
            double[] poses = readPoses(in);
            if (poses.length != count*13 || in.available() != 0) throw new IOException("Collision definition length mismatch");
            return new Definition(anchor, List.copyOf(geometry), poses);
        } catch (IOException error) { throw new IllegalArgumentException("Invalid collision definition", error); }
    }
    public static byte[] poses(double[] poses) { return encode(out -> writePoses(out, poses)); }
    public static double[] poses(byte[] bytes) {
        try (var in = input(bytes)) {
            double[] poses = readPoses(in);
            if (in.available() != 0) throw new IOException("Trailing pose data");
            return poses;
        } catch (IOException error) { throw new IllegalArgumentException("Invalid collision pose frame", error); }
    }
    private static void writePoses(DataOutputStream out, double[] poses) throws IOException {
        out.writeInt(poses.length);
        for (double value : poses) out.writeDouble(finite(value));
    }
    private static double[] readPoses(DataInputStream in) throws IOException {
        int count = count(in.readInt(), MAX_GEOMETRY*13);
        if (count % 13 != 0 || count*8L > in.available()) throw new IOException("Invalid collision pose count");
        double[] poses = new double[count];
        for (int i = 0; i < count; i++) poses[i] = finite(in.readDouble());
        for (int i = 0; i < count; i += 13) {
            double q = 0;
            for (int j = 3; j < 7; j++) q += poses[i+j]*poses[i+j];
            if (Math.abs(q-1) > .01) throw new IOException("Invalid collider orientation");
        }
        return poses;
    }
    private static DataInputStream input(byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Collision frame too large");
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    private static double finite(double value) throws IOException {
        if (!Double.isFinite(value)) throw new IOException("Non-finite collider data");
        return value;
    }
    private static int count(int value, int max) throws IOException {
        if (value < 0 || value > max) throw new IOException("Collision array size exceeds limit");
        return value;
    }
    @FunctionalInterface private interface Writer { void write(DataOutputStream out) throws IOException; }
    private static byte[] encode(Writer writer) {
        try (var buffer = new ByteArrayOutputStream(); var out = new DataOutputStream(buffer)) {
            writer.write(out);
            if (buffer.size() > MAX_BYTES) throw new IOException("Collision frame too large");
            return buffer.toByteArray();
        } catch (IOException error) { throw new IllegalArgumentException("Cannot encode collision frame", error); }
    }
}
