package dev.mujocraft.vs;

import dev.mujocraft.physics.Frames;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.entity.decoration.InteractionEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtFloat;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.UUID;

/**
 * Vanilla entities that show and target MuJoCo bodies. Display entities do not integrate anything.
 *
 * <p>1.20.1 Block Displays have no {@code teleport_duration} (added in 1.20.2): a position change snaps
 * on the client at the 20 Hz entity-update rate, while VS renders ships interpolated every frame. So the
 * display entity stays at a fixed origin and the whole pose goes into its {@code transformation}, which
 * the client interpolates per frame over {@code interpolation_duration} ticks.
 */
public final class ProbeDisplays {
    public static final String OWNER_TAG = "mujocraft_vs_ship_";
    /** Interpolate transformation (default) or the old per-tick position snap. Toggle for A/B checks. */
    public static volatile boolean interpolate = !"false".equals(System.getProperty("mujocraft.vs.displayInterpolation"));
    private static final int DEFAULT_TICKS = Integer.getInteger("mujocraft.vs.displayInterpolationTicks", 2);
    public static volatile int interpolationTicks = DEFAULT_TICKS;
    public static int interpolationTicksDefault() { return interpolate || DEFAULT_TICKS > 0 ? DEFAULT_TICKS : 0; }
    /** Visibility box half-size around the fixed origin; re-anchor (one snap) only if a body leaves it. */
    private static final float VISIBILITY = 48;
    private static final double REANCHOR_DISTANCE = 20;

    private ProbeDisplays() {}

    /** Spawn display + hitbox for a body and record their UUIDs on it. Game thread only. */
    public static void spawn(ServerWorld world, VsContactAttachment attachment, VsContactAttachment.Body body, long shipId) {
        DisplayEntity.BlockDisplayEntity display = new DisplayEntity.BlockDisplayEntity(EntityType.BLOCK_DISPLAY, world);
        display.addCommandTag(OWNER_TAG + shipId);
        Vec3d origin = origin(attachment, center(attachment, body));
        display.setPosition(origin.x, origin.y, origin.z);
        InteractionEntity hitbox = new InteractionEntity(EntityType.INTERACTION, world);
        hitbox.addCommandTag(OWNER_TAG + shipId);
        NbtCompound size = hitbox.writeNbt(new NbtCompound());
        size.putFloat("width", (float) (body.halfExtent * 2.4));
        size.putFloat("height", (float) (body.halfExtent * 2.4));
        hitbox.readNbt(size);
        body.displayUuid = display.getUuidAsString();
        body.hitboxUuid = hitbox.getUuidAsString();
        update(display, hitbox, attachment, body);
        world.spawnEntity(display);
        world.spawnEntity(hitbox);
    }

    /** Per game tick: copy the latest physics-thread state of every body into its vanilla entities. */
    public static void updateAll(ServerWorld world, VsContactAttachment attachment) {
        for (VsContactAttachment.Body body : attachment.bodies) {
            Entity display = entity(world, body.displayUuid);
            Entity hitbox = entity(world, body.hitboxUuid);
            update(display instanceof DisplayEntity.BlockDisplayEntity d ? d : null,
                hitbox instanceof InteractionEntity i ? i : null, attachment, body);
        }
    }

    public static void discard(ServerWorld world, VsContactAttachment.Body body) {
        Entity display = entity(world, body.displayUuid);
        if (display != null) display.discard();
        Entity hitbox = entity(world, body.hitboxUuid);
        if (hitbox != null) hitbox.discard();
    }

    public static boolean isProbeEntity(Entity entity) {
        return entity instanceof DisplayEntity.BlockDisplayEntity || entity instanceof InteractionEntity;
    }

    static Entity entity(ServerWorld world, String uuid) {
        return uuid == null ? null : world.getEntity(UUID.fromString(uuid));
    }

    /** Minecraft world center of a body. */
    public static Vec3d center(VsContactAttachment attachment, VsContactAttachment.Body body) {
        double[] s = body.state;
        double[] p = Frames.toMinecraft(s[0], s[1], s[2]);
        return new Vec3d(p[0] + attachment.anchor[0], p[1] + attachment.anchor[1], p[2] + attachment.anchor[2]);
    }

    private static Vec3d origin(VsContactAttachment attachment, Vec3d center) {
        double y = attachment.hasGround ? attachment.groundY : center.y - 4;
        return new Vec3d(center.x, Math.min(y, center.y), center.z);
    }

    private static void update(DisplayEntity.BlockDisplayEntity display, InteractionEntity hitbox,
                               VsContactAttachment attachment, VsContactAttachment.Body body) {
        double[] state = body.state;
        if (state == null) return;
        Vec3d center = center(attachment, body);
        if (hitbox != null) {
            double h = body.halfExtent * 1.2;
            hitbox.setPosition(center.x, center.y - h, center.z);
        }
        if (display == null) return;
        double[] q = Frames.quaternionToMinecraft(state[3], state[4], state[5], state[6]);
        Quaterniond rotation = new Quaterniond(q[1], q[2], q[3], q[0]);
        double half = body.halfExtent;
        // Rotate the centred block, including its corner origin offset.
        Vector3d corner = rotation.transform(new Vector3d(-half, -half, -half));
        Vec3d base;
        if (interpolate) {
            base = display.getPos();
            if (base.squaredDistanceTo(center) > REANCHOR_DISTANCE * REANCHOR_DISTANCE) {
                base = origin(attachment, center);
                display.setPosition(base.x, base.y, base.z);
            }
        } else {
            base = center;
            display.setPosition(center.x, center.y, center.z);
        }
        NbtCompound nbt = display.writeNbt(new NbtCompound());
        NbtCompound block = new NbtCompound();
        block.putString("Name", body.block);
        nbt.put("block_state", block);
        NbtCompound transform = new NbtCompound();
        transform.put("translation", floats(center.x - base.x + corner.x, center.y - base.y + corner.y, center.z - base.z + corner.z));
        transform.put("scale", floats(2 * half, 2 * half, 2 * half));
        transform.put("left_rotation", floats(q[1], q[2], q[3], q[0]));
        transform.put("right_rotation", floats(0, 0, 0, 1));
        nbt.put("transformation", transform);
        int ticks = interpolate ? Math.max(1, interpolationTicks) : 0;
        nbt.putInt("interpolation_duration", ticks);
        // Forced tracked-data write: the client restarts interpolation from its current lerped pose.
        nbt.putInt("start_interpolation", 0);
        nbt.putFloat("width", interpolate ? 2 * VISIBILITY : 0);
        nbt.putFloat("height", interpolate ? VISIBILITY : 0);
        nbt.putFloat("view_range", 2.0f);
        NbtCompound brightness = new NbtCompound();
        brightness.putInt("sky", 15);
        brightness.putInt("block", 15);
        nbt.put("brightness", brightness);
        display.readNbt(nbt);
    }

    private static NbtList floats(double... values) {
        NbtList list = new NbtList();
        for (double value : values) list.add(NbtFloat.of((float) value));
        return list;
    }
}
