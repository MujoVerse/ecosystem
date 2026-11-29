package dev.mujocraft.entity;

import dev.mujocraft.api.Impulsable;
import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.world.PhysicsWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** A disposable prop. MuJoCo owns every pose; the Minecraft entity only tracks and renders it. */
public final class RagdollEntity extends Entity implements PhysicsParticipant, Impulsable {
    public enum Link {
        TORSO("torso", 16, 16, 8, 12, 4, -12),
        HEAD("head", 0, 0, 8, 8, 8, -8),
        RIGHT_ARM("right_arm", 40, 16, 4, 6, 4, -2),
        RIGHT_FOREARM("right_forearm", 40, 22, 4, 6, 4, 0),
        LEFT_ARM("left_arm", 32, 48, 4, 6, 4, -2),
        LEFT_FOREARM("left_forearm", 32, 54, 4, 6, 4, 0),
        RIGHT_THIGH("right_thigh", 0, 16, 4, 6, 4, 0),
        RIGHT_SHIN("right_shin", 0, 22, 4, 6, 4, 0),
        LEFT_THIGH("left_thigh", 16, 48, 4, 6, 4, 0),
        LEFT_SHIN("left_shin", 16, 54, 4, 6, 4, 0);

        public final int u, v, width, height, depth, top;
        private final String body;
        private final Box box;

        Link(String body, int u, int v, int width, int height, int depth, int top) {
            this.body = body;
            this.u = u;
            this.v = v;
            this.width = width;
            this.height = height;
            this.depth = depth;
            this.top = top;
            box = new Box(-width / 32.0, -(top + height) / 16.0, -depth / 32.0,
                width / 32.0, -top / 16.0, depth / 32.0);
        }
    }

    public record Pose(Vec3d offset, Quaternionf rotation) {}

    private static final Link[] LINKS = Link.values();
    private static final int POSE_BYTES = LINKS.length * 7 * Float.BYTES;
    private static final TrackedData<String> POSES =
        DataTracker.registerData(RagdollEntity.class, TrackedDataHandlerRegistry.STRING);
    private static Path modelPath;
    private RobotModel model;
    private String[] bodyNames;
    private Pose[] previous, current, received;
    private Vec3d positionTarget;

    public RagdollEntity(EntityType<? extends RagdollEntity> type, World world) {
        super(type, world);
        noClip = true;
        setNoGravity(true);
    }

    public void place(Vec3d feet, float yaw) {
        refreshPositionAndAngles(feet.x, feet.y + .75, feet.z, yaw, 0);
        setBoundingBox(physicsBounds());
    }

    @Override protected void initDataTracker(DataTracker.Builder builder) { builder.add(POSES, ""); }
    @Override public UUID physicsId() { return getUuid(); }

    @Override public RobotModel model() {
        if (model == null) {
            model = new RobotModel("ragdoll_" + getUuidAsString().replace('-', '_') + "_", modelPath(), Link.TORSO.body);
            bodyNames = Arrays.stream(LINKS).map(link -> model.qualified(link.body)).toArray(String[]::new);
        }
        return model;
    }

    private static synchronized Path modelPath() {
        if (modelPath == null) {
            try (var xml = Objects.requireNonNull(RagdollEntity.class.getResourceAsStream("/data/mujocraft/physics/ragdoll.xml"))) {
                Path file = Files.createTempFile("mujocraft-ragdoll-", ".xml");
                file.toFile().deleteOnExit();
                Files.copy(xml, file, StandardCopyOption.REPLACE_EXISTING);
                modelPath = file;
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load the MujoCraft ragdoll model", failure);
            }
        }
        return modelPath;
    }

    @Override public void initialize(PhysicsBackend physics, Vec3d anchor) {
        double[] p = Frames.toMujoco(getX() - anchor.x, getY() - anchor.y, getZ() - anchor.z);
        double angle = Math.toRadians(180 - getYaw()) / 2;
        physics.setState(model().qualified(Link.TORSO.body),
            new double[] {p[0], p[1], p[2], Math.cos(angle), 0, 0, Math.sin(angle), 0, 0, 0, 0, 0, 0});
        afterTick(physics, anchor);
    }

    @Override public void beforeStep(PhysicsBackend physics, long substep) {}

    @Override public void afterTick(PhysicsBackend physics, Vec3d anchor) {
        double[] poses = physics.bodyPoses(bodyNames);
        setPosition(anchor.add(poses[0], poses[2], -poses[1]));
        var bytes = ByteBuffer.allocate(POSE_BYTES);
        var next = new Pose[LINKS.length];
        for (int i = 0; i < LINKS.length; i++) {
            int k = i * 7;
            var offset = new Vec3d(poses[k] - poses[0], poses[k + 2] - poses[2], poses[1] - poses[k + 1]);
            var rotation = new Quaternionf((float) poses[k + 4], (float) poses[k + 6],
                (float) -poses[k + 5], (float) poses[k + 3]);
            next[i] = new Pose(offset, rotation);
            bytes.putFloat((float) offset.x).putFloat((float) offset.y).putFloat((float) offset.z);
            bytes.putFloat(rotation.x).putFloat(rotation.y).putFloat(rotation.z).putFloat(rotation.w);
        }
        current = next;
        setBoundingBox(physicsBounds());
        dataTracker.set(POSES, Base64.getEncoder().encodeToString(bytes.array()));
    }

    @Override public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (!getWorld().isClient || !POSES.equals(data) || dataTracker.get(POSES).isEmpty()) return;
        var bytes = ByteBuffer.wrap(Base64.getDecoder().decode(dataTracker.get(POSES)));
        if (bytes.remaining() != POSE_BYTES) return;
        var next = new Pose[LINKS.length];
        for (int i = 0; i < LINKS.length; i++) {
            var offset = new Vec3d(bytes.getFloat(), bytes.getFloat(), bytes.getFloat());
            var rotation = new Quaternionf(bytes.getFloat(), bytes.getFloat(), bytes.getFloat(), bytes.getFloat());
            next[i] = new Pose(offset, rotation);
        }
        if (current == null) current = previous = next;
        received = next;
    }

    @Override public void updateTrackedPositionAndAngles(double x, double y, double z, float yaw, float pitch, int steps) {
        positionTarget = new Vec3d(x, y, z);
    }

    @Override public void tick() {
        super.tick();
        if (getWorld().isClient) {
            previous = current;
            if (received != null) current = received;
            if (positionTarget != null) {
                setPosition(positionTarget);
                positionTarget = null;
            }
            setBoundingBox(physicsBounds());
        }
    }

    public Pose pose(Link link, float delta) {
        if (current == null) return null;
        Pose end = current[link.ordinal()];
        if (previous == null || previous == current) return end;
        Pose start = previous[link.ordinal()];
        return new Pose(start.offset.lerp(end.offset, delta), new Quaternionf(start.rotation).slerp(end.rotation, delta));
    }

    @Override public Box physicsBounds() {
        if (current == null) return new Box(-.5, -.75, -.5, .5, 1.25, .5).offset(getPos());
        Box bounds = null;
        for (Link link : LINKS) {
            Pose pose = current[link.ordinal()];
            Box box = link.box;
            Vec3d center = getPos().add(pose.offset);
            for (int corner = 0; corner < 8; corner++) {
                var v = new Vector3f((float) ((corner & 1) == 0 ? box.minX : box.maxX),
                    (float) ((corner & 2) == 0 ? box.minY : box.maxY),
                    (float) ((corner & 4) == 0 ? box.minZ : box.maxZ));
                pose.rotation.transform(v);
                Vec3d point = center.add(v.x, v.y, v.z);
                Box at = new Box(point, point);
                bounds = bounds == null ? at : bounds.union(at);
            }
        }
        return bounds;
    }

    @Override public double impulseMass() { return 40; }

    @Override public void applyImpulse(Vec3d impulse, Vec3d worldPoint) {
        if (!(getWorld() instanceof ServerWorld server) || isRemoved()) return;
        PhysicsWorld physics = PhysicsWorld.get(server);
        physics.register(this);
        physics.prepareScene();
        Link closest = Link.TORSO;
        Vec3d contact = worldPoint;
        double distance = Double.POSITIVE_INFINITY;
        for (Link link : LINKS) {
            Pose pose = current[link.ordinal()];
            Vec3d origin = getPos().add(pose.offset);
            Vec3d delta = worldPoint.subtract(origin);
            var local = new Vector3f((float) delta.x, (float) delta.y, (float) delta.z);
            pose.rotation.transformInverse(local);
            Box box = link.box;
            var onLink = new Vector3f((float) Math.clamp(local.x, box.minX, box.maxX),
                (float) Math.clamp(local.y, box.minY, box.maxY), (float) Math.clamp(local.z, box.minZ, box.maxZ));
            double candidate = local.distanceSquared(onLink);
            if (candidate < distance) {
                closest = link;
                distance = candidate;
                pose.rotation.transform(onLink);
                contact = origin.add(onLink.x, onLink.y, onLink.z);
            }
        }
        physics.impulseAt(model().qualified(closest.body), impulse, contact);
    }

    @Override public boolean canHit() { return true; }
    @Override public boolean isCollidable() { return false; }
    @Override protected void readCustomDataFromNbt(NbtCompound nbt) {}
    @Override protected void writeCustomDataToNbt(NbtCompound nbt) {}
}
