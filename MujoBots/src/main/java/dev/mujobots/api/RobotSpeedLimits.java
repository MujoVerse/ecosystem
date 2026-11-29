package dev.mujobots.api;

import com.google.gson.*;
import dev.mujobots.pack.RobotPacks;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Server-owned WALK overrides, independent of immutable policy/model contracts. */
public final class RobotSpeedLimits {
    public record Envelope(double minimumForward, double maximumForward, double maximumLateral, double maximumYawRate) {
        public Envelope {
            if (!Double.isFinite(minimumForward) || !Double.isFinite(maximumForward)
                    || !Double.isFinite(maximumLateral) || !Double.isFinite(maximumYawRate)
                    || minimumForward > 0 || maximumForward < 0 || maximumLateral < 0 || maximumYawRate < 0)
                throw new IllegalArgumentException("Speed limits must be finite; minimum_forward <= 0; other limits >= 0");
        }
        public static Envelope of(RobotCapabilities c) {
            return new Envelope(c.minimumForward(), c.maximumForward(), c.maximumLateral(), c.maximumYawRate());
        }
        public static Envelope of(double[] values) {
            if (values.length != 4) throw new IllegalArgumentException("Expected four WALK limits");
            return new Envelope(values[0], values[1], values[2], values[3]);
        }
        public double[] values() { return new double[]{minimumForward, maximumForward, maximumLateral, maximumYawRate}; }
        public double[] clamp(double forward, double lateral, double yaw) {
            if (!Double.isFinite(forward) || !Double.isFinite(lateral) || !Double.isFinite(yaw))
                throw new IllegalArgumentException("WALK commands must be finite");
            return new double[]{Math.clamp(forward, minimumForward, maximumForward),
                Math.clamp(lateral, -maximumLateral, maximumLateral), Math.clamp(yaw, -maximumYawRate, maximumYawRate)};
        }
        public RobotCapabilities apply(RobotCapabilities c) {
            return new RobotCapabilities(minimumForward, maximumForward, maximumLateral, maximumYawRate,
                c.minimumHeadYaw(), c.maximumHeadYaw(), c.minimumHeadPitch(), c.maximumHeadPitch(),
                c.shooting(), c.minimumShotSpeed(), c.maximumShotSpeed(), c.recovery(), c.dribble());
        }
        public JsonObject json() {
            var value = new JsonObject();
            value.addProperty("minimum_forward", minimumForward); value.addProperty("maximum_forward", maximumForward);
            value.addProperty("maximum_lateral", maximumLateral); value.addProperty("maximum_yaw_rate", maximumYawRate);
            return value;
        }
        public static Envelope read(JsonObject value) {
            Set<String> fields = Set.of("minimum_forward", "maximum_forward", "maximum_lateral", "maximum_yaw_rate");
            if (!value.keySet().equals(fields)) throw new IllegalArgumentException("Expected speed fields " + fields);
            for (String field : fields)
                if (!value.get(field).isJsonPrimitive() || !value.getAsJsonPrimitive(field).isNumber())
                    throw new IllegalArgumentException("Expected numeric speed field " + field);
            return new Envelope(value.get("minimum_forward").getAsDouble(), value.get("maximum_forward").getAsDouble(),
                value.get("maximum_lateral").getAsDouble(), value.get("maximum_yaw_rate").getAsDouble());
        }
    }
    public record Key(String robot, String profile) {}
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile Map<Key, Envelope> overrides = Map.of();
    private static Path configPath;
    private RobotSpeedLimits() {}
    public static String profile(RobotDefinition definition) {
        if (definition.data().has("motion_profile") && definition.data().has("motion")) return definition.string("motion_profile", "default");
        if (definition.data().has("motion")) return RobotMotionProfiles.defaultId(definition);
        return definition.string("speed_profile", "default");
    }
    public static Envelope resolve(String robot, String profile, double[] defaults) {
        return overrides.getOrDefault(new Key(robot, profile), Envelope.of(defaults));
    }
    public static RobotCapabilities apply(RobotDefinition definition, RobotCapabilities defaults) {
        return overrides.getOrDefault(new Key(definition.id(), profile(definition)), Envelope.of(defaults)).apply(defaults);
    }
    public static synchronized void initialize(Path path, Collection<RobotDefinition> definitions) throws IOException {
        configPath = path;
        reload(definitions);
    }
    public static synchronized int reload(Collection<RobotDefinition> definitions) throws IOException {
        if (configPath == null) throw new IllegalStateException("Speed configuration is not initialized");
        JsonObject document;
        if (Files.exists(configPath)) {
            try { document = JsonParser.parseString(Files.readString(configPath, StandardCharsets.UTF_8)).getAsJsonObject(); }
            catch (RuntimeException error) { throw new IllegalArgumentException("Invalid speed configuration: " + configPath, error); }
        } else {
            document = new JsonObject(); document.addProperty("version", 1);
            document.add("robots", new JsonObject());
        }
        Map<Key, Envelope> next = parse(document);
        boolean changed = !Files.exists(configPath);
        JsonObject robots = document.getAsJsonObject("robots");
        for (var definition : definitions) {
            if (!definition.live()) continue;
            JsonObject profiles = robots.has(definition.id()) ? robots.getAsJsonObject(definition.id()) : new JsonObject();
            robots.add(definition.id(), profiles);
            for (var motion : RobotMotionProfiles.profiles(definition)) {
                var selected = RobotMotionProfiles.select(definition, motion.id());
                String id = definition.data().has("motion") ? motion.id() : profile(definition);
                var key = new Key(definition.id(), id);
                if (!next.containsKey(key)) {
                    Envelope defaults = packaged(selected);
                    profiles.add(id, defaults.json()); next.put(key, defaults); changed = true;
                }
            }
        }
        if (changed) {
            Files.createDirectories(configPath.toAbsolutePath().getParent());
            Path temp = Files.createTempFile(configPath.toAbsolutePath().getParent(), "speed-limits-", ".tmp");
            try {
                Files.writeString(temp, GSON.toJson(document) + "\n", StandardCharsets.UTF_8);
                try { Files.move(temp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException error) { Files.move(temp, configPath, StandardCopyOption.REPLACE_EXISTING); }
            } finally { Files.deleteIfExists(temp); }
        }
        overrides = Map.copyOf(next);
        return next.size();
    }
    public static Path path() { return configPath; }
    public static Envelope packaged(RobotDefinition definition) throws IOException {
        if (!definition.kind().equals("policy")) {
            var walk = definition.data().getAsJsonObject("capabilities").getAsJsonArray("walk");
            return Envelope.of(walk.asList().stream().mapToDouble(JsonElement::getAsDouble).toArray());
        }
        String name = "assets/mujobots/" + definition.root() + definition.string("policy", "policy.json");
        try (var input = RobotPacks.resource(name)) {
            if (input == null) throw new IOException("Missing " + name);
            var policy = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            var commands = policy.getAsJsonArray("commands");
            return new Envelope(commands.get(0).getAsJsonObject().getAsJsonArray("limits").get(0).getAsDouble(),
                commands.get(0).getAsJsonObject().getAsJsonArray("limits").get(1).getAsDouble(),
                commands.get(1).getAsJsonObject().getAsJsonArray("limits").get(1).getAsDouble(),
                commands.get(2).getAsJsonObject().getAsJsonArray("limits").get(1).getAsDouble());
        }
    }
    private static Map<Key, Envelope> parse(JsonObject document) {
        if (!document.keySet().equals(Set.of("version", "robots")) || !document.get("version").isJsonPrimitive()
                || !document.getAsJsonPrimitive("version").isNumber() || !document.get("version").getAsString().equals("1")
                || !document.get("robots").isJsonObject())
            throw new IllegalArgumentException("Expected speed configuration version 1 and robots object");
        var result = new LinkedHashMap<Key, Envelope>();
        for (var robot : document.getAsJsonObject("robots").entrySet()) {
            if (!robot.getKey().matches("[a-z][a-z0-9_]*") || !robot.getValue().isJsonObject())
                throw new IllegalArgumentException("Invalid speed robot " + robot.getKey());
            for (var profile : robot.getValue().getAsJsonObject().entrySet()) {
                if (!profile.getKey().matches("[a-z][a-z0-9_]*") || !profile.getValue().isJsonObject())
                    throw new IllegalArgumentException("Invalid speed profile " + profile.getKey());
                result.put(new Key(robot.getKey(), profile.getKey()), Envelope.read(profile.getValue().getAsJsonObject()));
            }
        }
        return result;
    }
}
