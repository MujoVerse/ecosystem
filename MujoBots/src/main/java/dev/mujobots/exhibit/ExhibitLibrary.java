package dev.mujobots.exhibit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.render.PoseTimeline;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Display-only robot catalogue exported by {@code scripts/export-exhibit.py}.
 * Loading an exhibit never creates a policy or a physics body.
 */
public final class ExhibitLibrary {
    private static final Logger LOGGER = LoggerFactory.getLogger("MujoBots/Exhibits");
    public static final String ROOT = "assets/mujobots/exhibits/";
    private static final int RMR_MAGIC = 0x31524d52;
    private static Map<String, Robot> robots;

    private ExhibitLibrary() {}

    /** One exported robot: bodies in pose order, mesh descriptors and its clips. */
    public record Robot(String id, String name, String nameZh, String maker, Integer year, String category,
                        int dof, double height, String license, String source, String blurb, String blurbZh,
                        List<String> bodies, JsonArray meshes, Map<String, Clip> clips, String defaultClip,
                        dev.mujobots.api.RobotDefinition visualSource) {
        public int bodyIndex(String body) { return bodies.indexOf(body); }
        public Clip clip(String key) { return clips.getOrDefault(key, clips.get(defaultClip)); }
        public String displayName(boolean chinese) { return chinese ? nameZh : name; }
    }

    /** Baked RMR1 frames: root offset (3) + per-body position (3) and wxyz quaternion (4). */
    public record Clip(String key, String label, float fps, boolean loop, float[][] frames) {
        public double seconds() { return frames.length / (double) fps; }
        public double wrap(double frame) {
            if (frames.length == 1) return 0;
            if (!loop) return Math.clamp(frame, 0, frames.length - 1);
            double length = frames.length;
            return frame - Math.floor(frame / length) * length;
        }
        public PoseTimeline.Sample sample(double frame) {
            frame = wrap(frame);
            int first = (int) frame, next = loop ? (first + 1) % frames.length : Math.min(first + 1, frames.length - 1);
            float alpha = (float) (frame - first);
            float[] a = frames[first], b = frames[next], links = new float[a.length - 3];
            for (int offset = 0; offset < links.length; offset += 7) {
                for (int axis = 0; axis < 3; axis++) {
                    links[offset + axis] = a[offset + 3 + axis] + alpha * (b[offset + 3 + axis] - a[offset + 3 + axis]);
                }
                Quaternionf rotation = new Quaternionf(a[offset + 7], a[offset + 8], a[offset + 9], a[offset + 6])
                    .slerp(new Quaternionf(b[offset + 7], b[offset + 8], b[offset + 9], b[offset + 6]), alpha).normalize();
                links[offset + 3] = rotation.w; links[offset + 4] = rotation.x;
                links[offset + 5] = rotation.y; links[offset + 6] = rotation.z;
            }
            return new PoseTimeline.Sample(frame, first, next, alpha,
                a[0] + alpha * (b[0] - a[0]), a[1] + alpha * (b[1] - a[1]), a[2] + alpha * (b[2] - a[2]), links);
        }
    }

    public static InputStream resource(String path) throws IOException {
        InputStream input = dev.mujobots.pack.RobotPacks.resource(ROOT + path);
        if (input == null) throw new IOException("Missing exhibit resource " + path);
        return input;
    }

    private static JsonObject json(String path) throws IOException {
        try (InputStream input = resource(path)) {
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    /** All exported robots in catalogue order; robots that fail to load are logged and skipped. */
    public static synchronized Map<String, Robot> robots() {
        if (robots != null) return robots;
        Map<String, Robot> loaded = new LinkedHashMap<>();
        for (String id : dev.mujobots.pack.RobotPacks.exhibits()) {
            try { loaded.put(id, load(id)); }
            catch (IOException | RuntimeException failure) { LOGGER.error("Skipping exhibit {}: {}",id,failure.toString()); }
        }
        robots = Collections.unmodifiableMap(loaded);
        LOGGER.info("Loaded {} display-only exhibit robots", robots.size());
        return robots;
    }

    public static Robot robot(String id) { return robots().get(id); }

    private static Robot load(String id) throws IOException {
        JsonObject manifest = json(id + "/robot.json");
        List<String> bodies = new ArrayList<>();
        manifest.getAsJsonArray("bodies").forEach(body -> bodies.add(body.getAsString()));
        Map<String, Clip> clips = new LinkedHashMap<>();
        for (var entry : manifest.getAsJsonObject("clips").entrySet()) {
            JsonObject description = entry.getValue().getAsJsonObject();
            clips.put(entry.getKey(), readClip(id, entry.getKey(), description, bodies.size()));
        }
        Integer year = manifest.get("year").isJsonNull() ? null : manifest.get("year").getAsInt();
        return new Robot(id, manifest.get("name").getAsString(), manifest.get("nameZh").getAsString(),
            manifest.get("maker").getAsString(), year, manifest.get("category").getAsString(),
            manifest.get("dof").getAsInt(), manifest.get("heightMetres").getAsDouble(),
            manifest.get("licenseSpdx").getAsString(), manifest.get("source").getAsString(),
            manifest.get("blurb").getAsString(), manifest.get("blurbZh").getAsString(),
            List.copyOf(bodies), manifest.getAsJsonArray("meshes"), Collections.unmodifiableMap(clips),
            manifest.get("defaultClip").getAsString(), ExhibitVisuals.resolve(id, bodies, manifest.get("visual"),
                dev.mujobots.api.RobotRegistry::get, path -> {
                    try (var input = dev.mujobots.pack.RobotPacks.resource(path)) {
                        if (input == null) throw new IOException("Missing " + path);
                        return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    } catch (IOException failure) { throw new IllegalStateException(failure); }
                }, LOGGER::warn));
    }

    private static Clip readClip(String id, String key, JsonObject description, int bodies) throws IOException {
        byte[] bytes;
        try (InputStream input = resource(id + "/" + description.get("resource").getAsString())) { bytes = input.readAllBytes(); }
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.getInt() != RMR_MAGIC || buffer.getInt() != 1) throw new IOException("Unknown exhibit pose format in " + id);
        int links = buffer.getInt(), count = buffer.getInt();
        float fps = buffer.getFloat();
        if (links != bodies) throw new IOException("Exhibit " + id + " clip " + key + " body layout mismatch");
        int width = 3 + links * 7;
        if (buffer.remaining() != count * width * 4) throw new IOException("Exhibit " + id + " clip " + key + " is truncated");
        float[][] frames = new float[count][width];
        for (float[] frame : frames) for (int i = 0; i < width; i++) frame[i] = buffer.getFloat();
        return new Clip(key, description.get("label").getAsString(), fps, description.get("loop").getAsBoolean(), frames);
    }
}
