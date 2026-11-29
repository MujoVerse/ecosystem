package dev.mujocraft.entity;

import dev.mujocraft.physics.Frames;
import dev.mujocraft.world.StructureDefinition;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;

/** Persistent block contents, synchronized pose, and no second movement solver. */
public final class StructureEntity extends Entity implements dev.mujocraft.api.Impulsable {
    /** STRING keeps the structure tracker stable in Replay Mod's vanilla registry. */
    private static final TrackedData<String> CONTENTS = DataTracker.registerData(StructureEntity.class, TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<Float> QW = DataTracker.registerData(StructureEntity.class, TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Float> QX = DataTracker.registerData(StructureEntity.class, TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Float> QY = DataTracker.registerData(StructureEntity.class, TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Float> QZ = DataTracker.registerData(StructureEntity.class, TrackedDataHandlerRegistry.FLOAT);
    private StructureDefinition definition;
    private final Quaternionf previousRotation = new Quaternionf();
    private final Quaternionf currentRenderRotation = new Quaternionf();
    private Vec3d interpolationTarget;
    private int interpolationSteps;
    private Vec3d linearVelocity = Vec3d.ZERO;
    // MuJoCo free-joint angular velocity is in the body's local frame, stored in the MC basis.
    private Vec3d localAngularVelocity = Vec3d.ZERO;

    public StructureEntity(EntityType<? extends StructureEntity> type, World world) {
        super(type, world);
        noClip = true;
        setNoGravity(true);
    }

    @Override protected void initDataTracker(DataTracker.Builder builder) {
        builder.add(CONTENTS, "");
        builder.add(QW, 1f); builder.add(QX, 0f); builder.add(QY, 0f); builder.add(QZ, 0f);
    }

    public void initialize(StructureDefinition definition, Vec3d position) {
        dataTracker.set(CONTENTS, encode(definition.trackingNbt()));
        this.definition = definition;
        setPosition(position);
        setBoundingBox(physicsBounds());
    }

    public StructureDefinition definition() {
        if (definition == null) {
            NbtCompound contents = decode(dataTracker.get(CONTENTS));
            if (contents != null && !contents.isEmpty()) {
                definition = StructureDefinition.fromNbt(getWorld(), contents);
            }
        }
        return definition;
    }

    public String bodyName() { return "body_" + getUuidAsString().replace('-', '_'); }
    public Quaternionf rotation() {
        return new Quaternionf(dataTracker.get(QX), dataTracker.get(QY), dataTracker.get(QZ), dataTracker.get(QW));
    }
    public Quaternionf renderRotation(float delta) { return new Quaternionf(previousRotation).slerp(currentRenderRotation, delta); }

    public double[] nativeState(Vec3d anchor) {
        double[] p = Frames.toMujoco(getX() - anchor.x, getY() - anchor.y, getZ() - anchor.z);
        Quaternionf q = rotation();
        double[] r = Frames.quaternionToMujoco(q.w, q.x, q.y, q.z);
        double[] v = Frames.toMujoco(linearVelocity.x, linearVelocity.y, linearVelocity.z);
        double[] a = Frames.toMujoco(localAngularVelocity.x, localAngularVelocity.y, localAngularVelocity.z);
        return new double[] {p[0], p[1], p[2], r[0], r[1], r[2], r[3], v[0], v[1], v[2], a[0], a[1], a[2]};
    }

    public void acceptNativeState(double[] state, Vec3d anchor) {
        double[] p = Frames.toMinecraft(state[0], state[1], state[2]);
        double[] q = Frames.quaternionToMinecraft(state[3], state[4], state[5], state[6]);
        dataTracker.set(QW, (float) q[0]); dataTracker.set(QX, (float) q[1]);
        dataTracker.set(QY, (float) q[2]); dataTracker.set(QZ, (float) q[3]);
        setPosition(p[0] + anchor.x, p[1] + anchor.y, p[2] + anchor.z);
        double[] v = Frames.toMinecraft(state[7], state[8], state[9]);
        double[] a = Frames.toMinecraft(state[10], state[11], state[12]);
        linearVelocity = new Vec3d(v[0], v[1], v[2]);
        localAngularVelocity = new Vec3d(a[0], a[1], a[2]);
        setBoundingBox(physicsBounds());
        velocityDirty = true;
    }

    public Vec3d physicalVelocity() { return linearVelocity; }

    /** Default MuJoCo geom density (700 kg/m³, see SceneXml) times the collision box volume. */
    @Override public double impulseMass() {
        double volume = 0;
        for (var box : definition().boxes()) volume += (box.maxX() - box.minX()) * (box.maxY() - box.minY()) * (box.maxZ() - box.minZ());
        return 700 * Math.max(volume, 1e-3);
    }

    @Override public void applyImpulse(Vec3d impulse, Vec3d worldPoint) {
        if (getWorld() instanceof net.minecraft.server.world.ServerWorld world) {
            dev.mujocraft.world.PhysicsWorld.get(world).impulseAt(this, impulse, worldPoint);
        }
    }

    public Box physicsBounds() {
        StructureDefinition contents = definition();
        if (contents == null) return new Box(getX() - .5, getY() - .5, getZ() - .5, getX() + .5, getY() + .5, getZ() + .5);
        Quaternionf q = rotation();
        Box result = null;
        for (var box : contents.boxes()) {
            for (int corner = 0; corner < 8; corner++) {
                Vector3f v = new Vector3f((float) ((corner & 1) == 0 ? box.minX() : box.maxX()),
                    (float) ((corner & 2) == 0 ? box.minY() : box.maxY()),
                    (float) ((corner & 4) == 0 ? box.minZ() : box.maxZ()));
                q.transform(v);
                double x = getX() + v.x, y = getY() + v.y, z = getZ() + v.z;
                result = result == null ? new Box(x, y, z, x, y, z)
                    : result.union(new Box(x, y, z, x, y, z));
            }
        }
        return result == null ? super.getBoundingBox() : result;
    }

    @Override public void tick() {
        previousRotation.set(currentRenderRotation);
        currentRenderRotation.set(rotation());
        if (getWorld().isClient && interpolationSteps > 0) {
            Vec3d next = getPos().lerp(interpolationTarget, 1.0 / interpolationSteps);
            setPosition(next);
            interpolationSteps--;
        }
        super.tick();
        setBoundingBox(physicsBounds());
    }

    @Override public void updateTrackedPositionAndAngles(double x, double y, double z, float yaw, float pitch, int steps) {
        interpolationTarget = new Vec3d(x, y, z);
        interpolationSteps = Math.max(1, steps);
    }

    @Override public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (CONTENTS.equals(data)) definition = null;
    }

    @Override public boolean isCollidable() { return false; }
    @Override public boolean canHit() { return true; }

    @Override protected void writeCustomDataToNbt(NbtCompound nbt) {
        NbtCompound contents = decode(dataTracker.get(CONTENTS));
        nbt.put("structure", contents == null ? new NbtCompound() : contents.copy());
        Quaternionf q = rotation();
        nbt.putFloat("qw", q.w); nbt.putFloat("qx", q.x); nbt.putFloat("qy", q.y); nbt.putFloat("qz", q.z);
        nbt.putDouble("vx", linearVelocity.x); nbt.putDouble("vy", linearVelocity.y); nbt.putDouble("vz", linearVelocity.z);
        nbt.putDouble("wx", localAngularVelocity.x); nbt.putDouble("wy", localAngularVelocity.y); nbt.putDouble("wz", localAngularVelocity.z);
    }

    @Override protected void readCustomDataFromNbt(NbtCompound nbt) {
        dataTracker.set(CONTENTS, encode(nbt.getCompound("structure").copy()));
        dataTracker.set(QW, nbt.contains("qw") ? nbt.getFloat("qw") : 1f);
        dataTracker.set(QX, nbt.getFloat("qx")); dataTracker.set(QY, nbt.getFloat("qy")); dataTracker.set(QZ, nbt.getFloat("qz"));
        previousRotation.set(rotation());
        currentRenderRotation.set(rotation());
        linearVelocity = new Vec3d(nbt.getDouble("vx"), nbt.getDouble("vy"), nbt.getDouble("vz"));
        localAngularVelocity = new Vec3d(nbt.getDouble("wx"), nbt.getDouble("wy"), nbt.getDouble("wz"));
    }

    private static String encode(NbtCompound payload) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(512);
            NbtIo.writeCompressed(payload, bytes);
            String encoded = Base64.getEncoder().encodeToString(bytes.toByteArray());
            if (encoded.length() > 32767) throw new IllegalArgumentException("Structure tracker exceeds STRING limit");
            return encoded;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot encode structure tracker", failure);
        }
    }

    private static NbtCompound decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length == 0 || bytes.length > 1_048_576) return null;
            return NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtSizeTracker.of(1_048_576));
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }
}
