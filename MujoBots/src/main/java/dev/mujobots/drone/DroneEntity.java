package dev.mujobots.drone;

import dev.mujobots.MujoBots;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseSynchronizer;
import dev.mujobots.render.PoseTimeline;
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
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** The entity tracks the native free body; vanilla never integrates its position. */
public final class DroneEntity extends Entity implements PhysicsParticipant {
    private static final TrackedData<String> POSES = tracked(TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<Integer> MOTORS = tracked(TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> MODE = tracked(TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Float> SPEED = tracked(TrackedDataHandlerRegistry.FLOAT);
    private static final double RADIUS = .36;
    private final PoseSynchronizer poses = new PoseSynchronizer();
    private final Quadrotor flight = new Quadrotor(DroneModel.active());
    private RobotModel model;
    private String body;
    private String[] motors;
    private double[] state = new double[]{0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    private Vec3d anchor = Vec3d.ZERO;
    private DroneTrace trace;
    private int groundTicks;
    DroneControl.Lease pilot;

    private static <T> TrackedData<T> tracked(net.minecraft.entity.data.TrackedDataHandler<T> type) {
        return DataTracker.registerData(DroneEntity.class, type);
    }

    public DroneEntity(EntityType<? extends DroneEntity> type, World world) {
        super(type, world);
        noClip = true;
        setNoGravity(true);
    }

    /** Deploy at a surface position, with the skids a few millimeters above it. */
    public static DroneEntity deploy(ServerWorld world, Vec3d surface, float yaw) {
        DroneEntity drone = new DroneEntity(DroneControl.TYPE, world);
        Vec3d center = surface.add(0, DroneModel.SKID_DEPTH + .006, 0);
        drone.refreshPositionAndAngles(center.x, center.y, center.z, yaw, 0);
        double half = Math.toRadians(180 - yaw) / 2;
        drone.state[3] = Math.cos(half);
        drone.state[6] = Math.sin(half);
        double radians = Math.toRadians(yaw);
        double span = DroneModel.ARM * (Math.abs(Math.cos(radians)) + Math.abs(Math.sin(radians))) + .086;
        var bounds = new Box(-span, -DroneModel.SKID_DEPTH, -span, span, .05, span).offset(center);
        BlockPos pos = BlockPos.ofFloored(center);
        if (!world.isInBuildLimit(pos) || !world.isChunkLoaded(pos) || !world.getWorldBorder().contains(bounds)
            || !world.isSpaceEmpty(drone, bounds)) return null;
        return world.spawnEntity(drone) ? drone : null;
    }

    @Override protected void initDataTracker(DataTracker.Builder builder) {
        builder.add(POSES, "").add(MOTORS, 0).add(MODE, 0).add(SPEED, 0f);
    }

    @Override public UUID physicsId() { return getUuid(); }
    @Override public RobotModel model() {
        if (model == null) {
            model = DroneModel.attachment("drone_" + getUuidAsString().replace('-', '_') + "_");
            body = model.qualified(model.rootBody());
            motors = DroneModel.motors(model);
        }
        return model;
    }

    @Override public Box physicsBounds() {
        return new Box(-RADIUS, -RADIUS, -RADIUS, RADIUS, RADIUS, RADIUS).offset(getPos());
    }

    @Override public void initialize(PhysicsBackend physics, Vec3d origin) {
        anchor = origin;
        Vec3d relative = getPos().subtract(origin);
        state[0] = relative.x; state[1] = -relative.z; state[2] = relative.y;
        physics.setState(body, state);
    }

    @Override public void beforeStep(PhysicsBackend physics, long substep) {
        double[] current = physics.state(body);
        double dt = physics.timestep();
        flight.step(current, dt);
        physics.controls(motors, flight.thrust());
        physics.externalWrench(body, flight.wrench());
        if (trace != null && substep % DroneTrace.STRIDE == 0
            && trace.append(substep, physics.time(), dt, physics.engineVersion(), current, anchor, flight)) {
            finishTrace();
        }
    }

    @Override public void afterTick(PhysicsBackend physics, Vec3d origin) {
        state = physics.state(body);
        setPosition(origin.x + state[0], origin.y + state[2], origin.z - state[1]);
        setBoundingBox(physicsBounds());
        if (flight.mode() == Quadrotor.Mode.LAND) {
            double[] contact = physics.contactWrench(body);
            if (Math.abs(state[9]) < .22 && contact[2] > .20 * DroneModel.active().massKg() * DroneModel.GRAVITY) {
                if (++groundTicks >= 4) flight.off();
            } else groundTicks = 0;
        } else groundTicks = 0;
        var q = Frames.quaternionToMinecraft(state[3], state[4], state[5], state[6]);
        long step = PhysicsWorld.get((ServerWorld) getWorld()).substeps();
        poses.capture(new PhysicsPoseFrame(step, getX(), getY(), getZ(),
            new float[]{0, 0, 0, (float) q[0], (float) q[1], (float) q[2], (float) q[3]}));
        dataTracker.set(POSES, PoseSynchronizer.encode(poses.batch(step, getWorld().getTime())));
        dataTracker.set(MODE, flight.mode().ordinal());
        dataTracker.set(SPEED, (float) Math.hypot(state[7], state[8]));
        int packed = 0;
        for (int i = 0; i < DroneModel.MOTORS; i++)
            packed |= Math.clamp((int) Math.round(255 * flight.rotorSpeed(i) / DroneModel.active().maxRotorRadPerSec()), 0, 255) << (i * 8);
        dataTracker.set(MOTORS, packed);
    }

    @Override public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (getWorld().isClient && POSES.equals(data)) {
            var pose = PoseSynchronizer.decode(dataTracker.get(POSES));
            if (pose != null) {
                poses.accept(getWorld(), getUuid(), pose);
                setPositionFromPose();
            }
        }
    }

    @Override public void tick() {
        super.tick();
        if (getWorld().isClient) setPositionFromPose();
        else DroneControl.tick(this);
        setBoundingBox(physicsBounds());
    }

    private void setPositionFromPose() {
        var sample = renderSample(0);
        if (sample != null) setPosition(sample.rootX(), sample.rootY(), sample.rootZ());
    }

    public PoseTimeline.Sample renderSample(float delta) { return poses.sample(getWorld(), getUuid(), delta); }
    public float rotorFraction(int i) { return ((dataTracker.get(MOTORS) >>> (i * 8)) & 255) / 255f; }
    public float horizontalSpeed() { return dataTracker.get(SPEED); }
    public Quadrotor.Mode mode() { return getWorld().isClient ? Quadrotor.Mode.values()[dataTracker.get(MODE)] : flight.mode(); }
    Quadrotor flight() { return flight; }
    public double[] nativeState() { return state.clone(); }
    public boolean linked() { return pilot != null; }
    public boolean recording() { return trace != null; }

    @Override public boolean canHit() { return !isRemoved(); }
    @Override public boolean isCollidable() { return false; }
    @Override public ActionResult interact(PlayerEntity player, Hand hand) {
        if (hand != Hand.MAIN_HAND || player.isSpectator()) return ActionResult.PASS;
        if (!getWorld().isClient) {
            if (!player.isSneaking()) {
                player.sendMessage(Text.translatable("drone.mujobots.pilot_required"), true);
            } else if (pilot == null && mode() == Quadrotor.Mode.OFF && state[7] * state[7]
                + state[8] * state[8] + state[9] * state[9] < .04 && !recording()) {
                if (!player.isCreative()) player.getInventory().offerOrDrop(DroneControl.KIT.getDefaultStack());
                discard();
            }
        }
        return ActionResult.success(getWorld().isClient);
    }

    public boolean startTrace() {
        if (trace != null || !(getWorld() instanceof ServerWorld world)) return false;
        var folder = world.getServer().getSavePath(WorldSavePath.ROOT).resolve("mujobots/drone");
        trace = new DroneTrace(folder, getUuid(), world.getRegistryKey().getValue().toString());
        return true;
    }

    public Path stopTrace() throws IOException {
        if (trace == null) return null;
        Path result = trace.write();
        trace = null;
        return result;
    }

    void finishTrace() {
        try {
            Path file = stopTrace();
            if (file != null) MujoBots.LOGGER.info("Saved drone telemetry: {}", file);
        } catch (IOException failure) {
            trace = null; // Automatic flush must not repeatedly retry inside the physics loop.
            MujoBots.LOGGER.error("Could not save drone telemetry for {}", getUuid(), failure);
        }
    }

    @Override protected void writeCustomDataToNbt(NbtCompound nbt) {
        var saved = new long[10];
        for (int i = 0; i < saved.length; i++) saved[i] = Double.doubleToLongBits(state[i + 3]);
        nbt.putLongArray("FlightState", saved);
    }

    @Override protected void readCustomDataFromNbt(NbtCompound nbt) {
        long[] saved = nbt.getLongArray("FlightState");
        if (saved.length != 10) return;
        var values = new double[10];
        for (int i = 0; i < values.length; i++) {
            values[i] = Double.longBitsToDouble(saved[i]);
            if (!Double.isFinite(values[i])) return;
        }
        double norm = values[0] * values[0] + values[1] * values[1] + values[2] * values[2] + values[3] * values[3];
        if (Math.abs(1 - norm) < .001) System.arraycopy(values, 0, state, 3, values.length);
    }
}
