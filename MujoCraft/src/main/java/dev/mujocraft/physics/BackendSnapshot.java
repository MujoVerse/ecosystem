package dev.mujocraft.physics;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** Versioned envelope only. The engine's integration payload stays opaque to callers. */
public final class BackendSnapshot {
    private static final int MAGIC = 0x4d434232; // MCB2; DataOutputStream, big endian
    private BackendSnapshot() {}

    public static String hash(String value) { return hash(value.getBytes(StandardCharsets.UTF_8)); }
    public static String hash(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    public static byte[] encode(String backend, Map<String, String> models, byte[] payload) {
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            out.writeInt(MAGIC); out.writeUTF(backend);
            var ordered = new TreeMap<>(models);
            out.writeUTF(hash(ordered.toString())); out.writeInt(ordered.size());
            for (var entry : ordered.entrySet()) { out.writeUTF(entry.getKey()); out.writeUTF(entry.getValue()); }
            out.writeInt(payload.length); out.write(payload);
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }
    public static byte[] decode(byte[] data, String backend, Map<String, String> currentModels) {
        try {
            var in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("Invalid physics snapshot envelope");
            String savedBackend = in.readUTF();
            if (!savedBackend.equals(backend)) throw new IllegalArgumentException("Physics snapshot backend '" + savedBackend
                + "' cannot be restored by '" + backend + "'; saves never migrate between backends");
            String version = in.readUTF(); int count = in.readInt();
            if (count < 0 || count > in.available() / 4) throw new IllegalArgumentException("Invalid snapshot model count");
            Map<String, String> models = new TreeMap<>();
            for (int i = 0; i < count; i++) models.put(in.readUTF(), in.readUTF());
            if (!hash(models.toString()).equals(version)) throw new IllegalArgumentException("Invalid snapshot model version");
            for (var entry : models.entrySet()) if (!entry.getValue().equals(currentModels.get(entry.getKey())))
                throw new IllegalArgumentException("Physics snapshot model version mismatch for '" + entry.getKey() + "'");
            int length = in.readInt();
            if (length < 0 || length != in.available()) throw new IllegalArgumentException("Invalid snapshot payload length");
            return in.readNBytes(length);
        } catch (IOException failure) { throw new IllegalArgumentException("Truncated physics snapshot", failure); }
    }
}
