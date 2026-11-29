package dev.mujobots.recording;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.mujobots.MujoBots;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.api.RobotRecoveryStatus;
import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Server-thread recorder. No filesystem work occurs on a sampled control step, except cap flush. */
public final class RobotRecordings {
    public static final int MAX_FRAMES = 30_000;
    public static final long MAX_BYTES = 128L * 1024 * 1024;
    private static final Map<UUID, Session> ACTIVE = new LinkedHashMap<>();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private RobotRecordings() {}

    public static Path start(Entity entity) throws IOException {
        if (!(entity instanceof ControllableRobot) || !(entity instanceof PhysicalRobot robot)
            || !(entity.getWorld() instanceof ServerWorld world))
            throw new IllegalArgumentException("Select a server-side physical controllable robot");
        if (ACTIVE.containsKey(entity.getUuid())) throw new IllegalArgumentException("Robot is already recording (or has a pending failed export)");
        RecordingLayout layout = robot.recordingLayout();
        Instant now = Instant.now();
        String type = dev.mujobots.api.RobotRegistry.id(entity);
        Path directory = world.getServer().getSavePath(WorldSavePath.ROOT).resolve("mujobots/recordings");
        String stem = type + "-" + entity.getUuidAsString().substring(0, 8) + "-" + STAMP.format(now);
        Path path = directory.resolve(stem + ".npz");
        // Repeated stop/start in the same second must preserve the earlier export.
        for (int suffix = 2; Files.exists(path) || Files.exists(metadataPath(path)); suffix++)
            path = directory.resolve(stem + "-" + suffix + ".npz");
        Session session = new Session(entity, robot, world, layout, path, now);
        ACTIVE.put(entity.getUuid(), session);
        return path;
    }

    public static List<String> list(MinecraftServer server) {
        return ACTIVE.values().stream().filter(s -> s.world.getServer() == server)
            .map(s -> s.entity.getUuidAsString() + " " + s.type + " frames=" + s.frames.size()
                + (s.stopped == null ? " recording" : " export failed; stop to retry") + " " + s.path.getFileName()).toList();
    }

    /** Number of frames actually sampled in this active session. Owning server thread only. */
    public static int frameCount(Entity entity) {
        Session session = ACTIVE.get(entity.getUuid());
        if (session == null) throw new IllegalArgumentException("Robot is not recording");
        return session.frames.size();
    }

    /** Called by each robot only at its actual policy/control boundary, after choosing this step's action. */
    public static void capture(PhysicalRobot robot, PhysicsBackend physics, long nativeStep) {
        Session session = ACTIVE.get(robot.physicsId());
        if (session == null || session.stopped != null) return;
        try { session.sample(physics, nativeStep); }
        catch (RuntimeException failure) {
            MujoBots.LOGGER.error("Recording sampling failed for {}; stopping export without interrupting robot control", robot.physicsId(), failure);
            flushSafely(session.entity, "sampling_error");
            return;
        }
        if (session.frames.size() >= session.frameLimit
            || physics.time() - session.frames.getFirst().time >= 600 - .002) {
            flushSafely(session.entity, "cap");
        }
    }

    public static Result stop(Entity entity, String reason) throws IOException {
        Session session = ACTIVE.get(entity.getUuid());
        if (session == null) throw new IllegalArgumentException("Robot is not recording");
        if (session.stopped == null) { session.stopped = Instant.now(); session.reason = reason; }
        session.write();
        ACTIVE.remove(entity.getUuid());
        return new Result(session.path, session.frames.size());
    }

    public static void flushSafely(Entity entity, String reason) {
        if (!ACTIVE.containsKey(entity.getUuid())) return;
        try {
            Result result = stop(entity, reason);
            MujoBots.LOGGER.info("Recording saved ({}): {} frames, {}", reason, result.frames(), result.path());
        } catch (IOException failure) {
            // Retain bounded frames for /record stop retry or SERVER_STOPPING; never discard on I/O failure.
            MujoBots.LOGGER.error("Recording export failed; buffered frames retained for {}", entity.getUuid(), failure);
        }
    }

    public static void stopAll(MinecraftServer server) {
        for (Session session : List.copyOf(ACTIVE.values()))
            if (session.world.getServer() == server) flushSafely(session.entity, "server_stop");
    }

    public static Path metadataPath(Path path) {
        String name = path.getFileName().toString();
        return path.resolveSibling(name.substring(0, name.length() - 4) + ".meta.json");
    }

    public record Result(Path path, int frames) {}
    private record Frame(double time, long step, double[] root, double[] q, double[] dq,
                         float[] action, long actionValid, double[] walk, double[] feet,
                         long recovery, long policy, double[] bodies, long referenceId, double referenceFrame) {}

    private static final class Session {
        final Entity entity;
        final PhysicalRobot robot;
        final ServerWorld world;
        final RecordingLayout layout;
        final Path path;
        final Instant started;
        final String type;
        final String[] joints, bodies, feet;
        final String[] jointNames, bodyNames, footNames;
        final int[] jointOrder;
        final int frameLimit;
        final List<Frame> frames = new ArrayList<>();
        final Map<String, Integer> policies = new LinkedHashMap<>();
        final Map<String, Integer> referenceIds = new LinkedHashMap<>();
        final List<JsonObject> references = new ArrayList<>();
        final Map<String, Object> meta = new LinkedHashMap<>();
        Instant stopped;
        String reason;

        Session(Entity entity, PhysicalRobot robot, ServerWorld world, RecordingLayout layout, Path path, Instant started) throws IOException {
            this.entity = entity; this.robot = robot; this.world = world; this.layout = layout;
            this.path = path; this.started = started; type = dev.mujobots.api.RobotRegistry.id(entity);
            jointOrder = RecordingLayout.nameOrder(layout.joints());
            jointNames = RecordingLayout.orderedNames(layout.joints(), jointOrder);
            bodyNames = RecordingLayout.orderedNames(layout.bodies(), RecordingLayout.nameOrder(layout.bodies()));
            joints = qualify(jointNames); bodies = qualify(bodyNames);
            String[] nativeFeet = robot.footBodies().toArray(String[]::new);
            feet = RecordingLayout.orderedNames(nativeFeet, RecordingLayout.nameOrder(nativeFeet));
            footNames = Arrays.stream(feet).map(s -> s.substring(robot.model().prefix().length())).toArray(String[]::new);
            // Conservative per-frame bound includes primitive payloads, array headers and list/record overhead.
            long frameBytes = 1024L + 8L * (1 + 7 + 2 * joints.length + 3 + 6 * feet.length + 7 * bodies.length) + 4L * joints.length;
            frameLimit = (int) Math.min(MAX_FRAMES, MAX_BYTES / frameBytes);
            meta.put("schema", "mujobots.recording.v2");
            meta.put("format_version", 2); meta.put("source", "sim"); meta.put("reference", null);
            meta.put("robot_type", type); meta.put("entity_uuid", entity.getUuidAsString());
            meta.put("dimension", world.getRegistryKey().getValue().toString());
            meta.put("mod_version", FabricLoader.getInstance().getModContainer("mujobots").orElseThrow().getMetadata().getVersion().getFriendlyString());
            JsonObject provenance = new JsonObject();
            for (String key : List.of("robot", "model", "sourceModelSha256", "sourceCommit", "sourcePolicySha256", "weightsRevision", "physicsAdaptation"))
                if (layout.manifest().has(key)) provenance.add(key, layout.manifest().get(key).deepCopy());
            meta.put("model_source", provenance);
            var definition=dev.mujobots.api.RobotRegistry.get(type);
            meta.put("model_path", definition!=null&&definition.live()
                ?definition.root()+definition.string("mjcf",""):layout.modelAssetPath(type));
            try { meta.put("model_file_sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(robot.model().mjcf())))); }
            catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
            boolean builtin=type.equals("t2")||type.equals("g1");
            meta.put("physics_step", .002);
            if(builtin)meta.put("control_rate",50);else meta.put("control_rate",layout.controlRate());
            meta.put("sampling", "Pre-integration control boundary, after the new action/command is selected; actual controller cadence. "
                +(builtin?"":"Data-driven policies use their declared rate; ")
                +"SONIC/WALK 50 Hz; optional AMP 30 Hz. Recovery preparation/protection also sampled at its 50 Hz control cadence.");
            meta.put("joint_names", jointNames); meta.put("body_names", bodyNames); meta.put("foot_names", footNames);
            meta.put("name_order", "Unsigned UTF-8 bytes, lexicographic; joint/body/foot names are also stored in NPZ. Numeric action is permuted from controller layout order to joint_names.");
            meta.put("root_body", robot.rootBody());
            var anchor = PhysicsWorld.get(world).anchor();
            meta.put("scene_anchor_minecraft", new double[]{anchor.x, anchor.y, anchor.z});
            meta.put("coordinate_frame", "mujoco_world_z_up"); meta.put("quaternion_order", "wxyz");
            meta.put("coordinates", "Absolute right-handed Z-up world, same as MinePilot body stream. MC absolute = (mj.x, mj.z, -mj.y). Quaternions WXYZ, body-to-world, no render interpolation. scene_anchor_minecraft is informational only. root_pose is the free-root body frame, body_pose uses body frames (not inertial COM).");
            meta.put("contact_measurement", "For each foot subtree: contactWrenchBetween(foot, world) minus contacts with every entity PhysicsParticipant root and free structure. Remaining contacts are static Minecraft terrain. World XYZ force ON foot; torque about foot inertial COM, including contact moment arm, not impulse. Instantaneous previous 2 ms solved contact, not a 20 ms average; pose is the current integration boundary. No gravity, actuator or joint constraint forces.");
            meta.put("action_convention", "Joint-name order; zero for unactuated policy outputs. "+(builtin?"":"POLICY/")
                +"WALK/SHOOT/recovery/SONIC are controller-clamped network actions before target scaling and blending (dimensionless); AMP is absolute target radians. action_valid=0 means no exposed network action, padded zeros. See per-frame policy and policy_names.");
            meta.put("start_real_time", started.toString()); meta.put("timestamp_timezone", "UTC");
            meta.put("frame_limit", frameLimit); meta.put("memory_limit_bytes", MAX_BYTES);
            Map<String, Integer> recoveryCodes = new LinkedHashMap<>();
            for (var state : RobotRecoveryStatus.State.values()) recoveryCodes.put(state.name(), state.ordinal());
            meta.put("recovery_codes", recoveryCodes);
        }

        String[] qualify(String[] names) { return Arrays.stream(names).map(robot.model()::qualified).toArray(String[]::new); }

        void sample(PhysicsBackend physics, long nativeStep) {
            var anchor = PhysicsWorld.get(world).anchor();
            double[] root = RecordingLayout.absolutePoses(Arrays.copyOf(physics.state(robot.model().qualified(robot.rootBody())), 7), anchor.x, anchor.y, anchor.z);
            double[] bodyPoses = RecordingLayout.absolutePoses(physics.bodyPoses(bodies), anchor.x, anchor.y, anchor.z);
            double[] wrench = new double[feet.length * 6];
            List<String> dynamicRoots = new ArrayList<>();
            for (Entity other : world.iterateEntities())
                if (other instanceof PhysicsParticipant participant && MujoBots.packAvailable(other))
                    dynamicRoots.add(participant.model().qualified(participant.model().rootBody()));
            for (var structure : PhysicsWorld.get(world).structures()) dynamicRoots.add(structure.bodyName());
            for (int i = 0; i < feet.length; i++) {
                double[] net = physics.contactWrenchBetween(feet[i], "world");
                for (String other : dynamicRoots) {
                    try {
                        double[] contact = physics.contactWrenchBetween(feet[i], other);
                        for (int j = 0; j < 6; j++) net[j] -= contact[j];
                    } catch (IllegalArgumentException missing) {
                        // An entity can spawn during beforeStep, before the next shared-scene rebuild.
                        // Unregistered/pending bodies have no contacts in this compiled model.
                        if (!("Unknown MuJoCo object: " + other).equals(missing.getMessage())) throw missing;
                    }
                }
                System.arraycopy(net, 0, wrench, 6 * i, 6);
            }
            double[] output = robot.lastPolicyAction();
            if (output.length != 0 && output.length != joints.length) throw new IllegalStateException("Action must follow recording joint order");
            float[] action = new float[joints.length];
            for (int i = 0; i < output.length; i++) action[i] = (float) output[jointOrder[i]];
            int policy = policies.computeIfAbsent(robot.recordingPolicy(), key -> policies.size());
            JsonObject reference = robot.recordingReference();
            long referenceId = -1; double referenceFrame = -1;
            if (frames.isEmpty()) meta.put("reference", reference == null ? null : reference.deepCopy());
            if (reference != null) {
                referenceFrame = reference.get("frame_offset").getAsDouble();
                JsonObject identity = reference.deepCopy(); identity.remove("frame_offset");
                referenceId = referenceIds.computeIfAbsent(identity.toString(), key -> {references.add(identity); return references.size()-1;});
            }
            frames.add(new Frame(physics.time(), nativeStep, root, physics.jointPositions(joints), physics.jointVelocities(joints),
                action, output.length == 0 ? 0 : 1, robot.walkCommand(), wrench,
                ((ControllableRobot) robot).recoveryStatus().state().ordinal(), policy, bodyPoses, referenceId, referenceFrame));
        }

        void write() throws IOException {
            Files.createDirectories(path.getParent());
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Map<String, Object> fields = new LinkedHashMap<>();
            int n = frames.size();
            try (NpzWriter npz = new NpzWriter(temp)) {
                npz.doubles("time", n, 1, i -> new double[]{frames.get(i).time});
                field(fields, "time", 1, "float64", "s", "Shared scene simulation time, not elapsed wall time");
                npz.longs("native_step", n, 1, i -> new long[]{frames.get(i).step});
                field(fields, "native_step", 1, "int64", "step", "Shared scene step before integration");
                npz.doubles("root_pose", n, 7, i -> frames.get(i).root);
                field(fields, "root_pose", 7, "float64", "m; unit quaternion", "XYZ + WXYZ");
                npz.doubles("qpos", n, joints.length, i -> frames.get(i).q);
                field(fields, "qpos", joints.length, "float64", "rad", "Hinge joints only, joint_names order; excludes free root");
                npz.doubles("qvel", n, joints.length, i -> frames.get(i).dq);
                field(fields, "qvel", joints.length, "float64", "rad/s", "joint_names order; excludes free root");
                npz.floats("action", n, joints.length, i -> frames.get(i).action);
                field(fields, "action", joints.length, "float32", "1 (AMP: rad)", "Joint-aligned last policy output; see action_convention");
                npz.longs("action_valid", n, 1, i -> new long[]{frames.get(i).actionValid});
                field(fields, "action_valid", 1, "int64", "bool", "1 if a network action is exposed, else 0");
                npz.doubles("walk_command", n, 3, i -> frames.get(i).walk);
                field(fields, "walk_command", 3, "float64", "m/s, m/s, rad/s", "Requested body-local forward, left, yaw rate");
                npz.doubles("foot_wrench", n, feet.length * 6, i -> frames.get(i).feet);
                field(fields, "foot_wrench", feet.length * 6, "float64", "N, N, N, N m, N m, N m per foot", "foot_names order; Fx Fy Fz Tx Ty Tz; see contact_measurement");
                npz.longs("recovery", n, 1, i -> new long[]{frames.get(i).recovery});
                field(fields, "recovery", 1, "int64", "code", "recovery_codes enum");
                npz.longs("policy", n, 1, i -> new long[]{frames.get(i).policy});
                field(fields, "policy", 1, "int64", "code", "Index into policy_names");
                npz.doubles("body_pose", n, bodies.length * 7, i -> frames.get(i).bodies);
                field(fields, "body_pose", bodies.length * 7, "float64", "m; unit quaternion", "Flattened body_names x (XYZ WXYZ); same boundary as qpos");
                npz.longs("reference_id", n, 1, i -> new long[]{frames.get(i).referenceId});
                field(fields, "reference_id", 1, "int64", "code", "Index into references; -1 if no known reference");
                npz.doubles("reference_frame", n, 1, i -> new double[]{frames.get(i).referenceFrame});
                field(fields, "reference_frame", 1, "float64", "clip frame", "Unwrapped fractional clip phase used by this inference; -1 if absent");
                for (var names : Map.of("joint_names", jointNames, "body_names", bodyNames, "foot_names", footNames).entrySet()) {
                    npz.strings(names.getKey(), names.getValue());
                    fields.put(names.getKey(), Map.of("shape", new int[]{names.getValue().length}, "dtype", "<U" + NpzWriter.unicodeWidth(names.getValue()),
                        "unit", "name", "description", "Unqualified names in lexicographic UTF-8 byte order; static axis, not a frame array"));
                }
            }
            meta.put("fields", fields); meta.put("policy_names", new ArrayList<>(policies.keySet()));
            meta.put("references", references);
            meta.put("stop_real_time", stopped.toString()); meta.put("stop_reason", reason); meta.put("frame_count", n);
            Path metaPath = metadataPath(path), metaTemp = metaPath.resolveSibling(metaPath.getFileName() + ".tmp");
            Files.writeString(metaTemp, new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(meta) + "\n");
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            Files.move(metaTemp, metaPath, StandardCopyOption.REPLACE_EXISTING);
        }

        void field(Map<String, Object> fields, String name, int columns, String dtype, String unit, String description) {
            fields.put(name, Map.of("shape", new int[]{frames.size(), columns}, "dtype", dtype, "unit", unit, "description", description));
        }
    }
}
