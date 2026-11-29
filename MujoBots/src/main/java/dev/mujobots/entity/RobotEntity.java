package dev.mujobots.entity;

import dev.mujobots.api.*;
import dev.mujobots.recording.RecordingLayout;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseSynchronizer;
import dev.mujobots.render.PoseTimeline;
import dev.mujocraft.api.Impulsable;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackend;
import net.minecraft.entity.*;
import net.minecraft.entity.data.*;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import java.util.List;
import java.util.UUID;

/** The only live robot entity. Identity is pack data; native behaviour is a controller kind. */
public final class RobotEntity extends Entity implements ControllableRobot, PhysicalRobot, Impulsable {
    private static final TrackedData<String> ROBOT = DataTracker.registerData(RobotEntity.class, TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<String> MOTION = DataTracker.registerData(RobotEntity.class, TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<String> POSES = DataTracker.registerData(RobotEntity.class, TrackedDataHandlerRegistry.STRING);
    private RobotController controller;
    private String runtimeFailure;
    private String owningPack = "";
    private NbtCompound unavailableState = new NbtCompound();
    private Vec3d interpolationTarget = Vec3d.ZERO;
    private int interpolationSteps;

    public RobotEntity(EntityType<? extends RobotEntity> type, World world) {
        super(type, world);
        noClip = true;
        setNoGravity(true);
    }
    /** Construction for loaders/fixtures; spawning admission belongs to RobotRegistry. */
    public static RobotEntity of(World world, String id) {
        var robot = new RobotEntity(dev.mujobots.MujoBots.ROBOT, world);
        robot.configure(id);
        return robot;
    }
    @Override protected void initDataTracker(DataTracker.Builder builder) { builder.add(ROBOT, ""); builder.add(MOTION, ""); builder.add(POSES, ""); }
    public String robotId() { return dataTracker == null ? "" : dataTracker.get(ROBOT); }
    public String motionProfile() {
        String selected=dataTracker.get(MOTION);
        return !selected.isEmpty()||definition()==null?selected:RobotMotionProfiles.defaultId(definition());
    }
    public RobotDefinition definition() { return RobotRegistry.get(robotId()); }
    public RobotController controller() {
        if (controller == null) throw new IllegalStateException(RobotRegistry.missingMessage(robotId()).getString());
        return controller;
    }
    public boolean packAvailable() { return controller != null; }
    public void configure(String id) {
        configure(id,"");
    }
    public void configure(String id,String motion) {
        if (controller != null) {
            String selected=motion.isEmpty()?RobotMotionProfiles.defaultId(definition()):motion;
            if(!id.equals(robotId())||!selected.equals(motionProfile()))throw new IllegalStateException("Robot identity/motion profile is fixed after construction");
            return;
        }
        dataTracker.set(MOTION, motion);
        dataTracker.set(ROBOT, id);
        if (controller == null) loadController();
    }
    private void loadController() {
        var entry = definition();
        if (entry == null || !entry.live()) return;
        owningPack = entry.packId();
        var kind=RobotControllerKinds.get(entry.kind());
        if(!getWorld().isClient) {
            runtimeFailure=kind.runtimeFailure();
            if(runtimeFailure!=null)return;
        }
        try { controller = kind.create(this, RobotMotionProfiles.select(entry,dataTracker.get(MOTION))); }
        catch(IllegalArgumentException error) {runtimeFailure="Motion profile unavailable: "+error.getMessage();return;}
        calculateDimensions();
    }
    public String poseData() { return dataTracker.get(POSES); }
    public void publishPoses(String data) { dataTracker.set(POSES, data); }
    @Override public void onTrackedDataSet(TrackedData<?> key) {
        super.onTrackedDataSet(key);
        if (ROBOT.equals(key) && controller == null) loadController();
        if (MOTION.equals(key) && getWorld().isClient) {controller=null;loadController();}
        if (POSES.equals(key) && controller != null) {
            var batch = PoseSynchronizer.decode(poseData());
            if (batch != null) controller.acceptPoses(batch);
        }
    }
    @Override public EntityDimensions getDimensions(EntityPose pose) {
        var entry = definition();
        return entry == null ? super.getDimensions(pose)
            : EntityDimensions.fixed((float)entry.number("width"), (float)entry.number("height"));
    }
    @Override public Text getName() {
        if(runtimeFailure!=null)return Text.translatable("message.mujobots.runtime",robotId(),runtimeFailure);
        if (!packAvailable()) return RobotRegistry.missingMessage(robotId(),owningPack.isEmpty()?RobotRegistry.packFor(robotId()):owningPack);
        return hasCustomName() ? getCustomName() : definition().displayName();
    }
    public void spawnAt(Vec3d feet, float yaw) { controller().spawnAt(feet, yaw); }
    public void walk(double forward, double left, double turn) { controller().walk(forward, left, turn); }
    public RobotDribble dribble() { return packAvailable() ? controller.dribble() : null; }
    public void stopBallSkill() { if (packAvailable()) controller.stopBallSkill(); }
    public void startBallSkill() { if (packAvailable()) controller.startBallSkill(); }
    public BallSkill ballSkill() { return packAvailable() ? controller.ballSkill() : null; }
    public NbtCompound controllerState() { return controller().handoff()==null?new NbtCompound():controller().handoff().locomotionState(); }
    public byte[] nativeSnapshot() { return controller().nativeSnapshot(); }
    public double[] rootState() { return controller().rootState(); }
    @Override public UUID physicsId() { return getUuid(); }
    @Override public RobotModel model() { return controller().model(); }
    @Override public Box physicsBounds() { return packAvailable() ? controller.physicsBounds() : getBoundingBox(); }
    @Override public void initialize(PhysicsBackend physics, Vec3d anchor) { controller().initialize(physics, anchor); }
    @Override public void afterRebuild(PhysicsBackend physics, Vec3d anchor) { controller().afterRebuild(physics, anchor); }
    @Override public void beforeStep(PhysicsBackend physics, long step) { controller().beforeStep(physics, step); }
    @Override public void afterTick(PhysicsBackend physics, Vec3d anchor) { controller().afterTick(physics, anchor); }
    @Override public RobotCapabilities capabilities() { return packAvailable() ? controller.capabilities() : RobotCapabilities.NONE; }
    @Override public FootballCapabilities footballCapabilities() { return packAvailable()?controller.footballCapabilities():FootballCapabilities.NONE; }
    @Override public boolean requestFootball(FootballRequest request) { return packAvailable()&&controller.requestFootball(request); }
    @Override public RobotControlSource controlSource() { return packAvailable() ? controller.controlSource() : null; }
    @Override public boolean claimControl(RobotControlSource source) { return packAvailable() && controller.claimControl(source); }
    @Override public void releaseControl(String reason) { if (packAvailable()) controller.releaseControl(reason); }
    @Override public boolean requestRecovery() { return packAvailable() && controller.requestRecovery(); }
    @Override public RobotRecoveryStatus recoveryStatus() {
        return packAvailable() ? controller.recoveryStatus()
            : new RobotRecoveryStatus(RobotRecoveryStatus.State.READY, false, false, "", 0, getName().getString());
    }
    @Override public RobotObservation observation() { return controller().observation(); }
    @Override public long physicsSteps() { return packAvailable() ? controller.physicsSteps() : 0; }
    @Override public long policySteps() { return packAvailable() ? controller.policySteps() : 0; }
    @Override public long ballSkillPolicySteps() { return packAvailable() ? controller.ballSkillPolicySteps() : 0; }
    @Override public double uprightCosine() { return packAvailable() ? controller.uprightCosine() : 1; }
    @Override public double[] walkCommand() { return packAvailable() ? controller.walkCommand() : new double[3]; }
    @Override public void stopMotion() { if (packAvailable()) controller.stopMotion(); }
    @Override public boolean ballSkillActive() { return packAvailable() && controller.ballSkillActive(); }
    @Override public double standingHeight() { return packAvailable() ? controller.standingHeight() : 0; }
    @Override public PoseTimeline.Sample renderSample(float delta) { return packAvailable() ? controller.renderSample(delta) : null; }
    @Override public List<PhysicsPoseFrame> renderFrames() { return packAvailable() ? controller.renderFrames() : List.of(); }
    @Override public int bodyIndex(String name) { return packAvailable() ? controller.bodyIndex(name) : -1; }
    @Override public String rootBody() { return controller().rootBody(); }
    @Override public String viewBody() { return controller().viewBody(); }
    @Override public double[] viewOffset() { return controller().viewOffset(); }
    @Override public List<String> footBodies() { return controller().footBodies(); }
    @Override public RecordingLayout recordingLayout() { return controller().recordingLayout(); }
    @Override public double[] lastPolicyAction() { return controller().lastPolicyAction(); }
    @Override public String recordingPolicy() { return controller().recordingPolicy(); }
    @Override public com.google.gson.JsonObject recordingReference() { return controller().recordingReference(); }
    @Override public double impulseMass() { return packAvailable() ? controller.impulseMass() : 0; }
    @Override public void applyImpulse(Vec3d impulse, Vec3d point) { if (packAvailable()) controller.applyImpulse(impulse, point); }
    public RobotAppearance appearance() { return packAvailable() ? controller.appearance() : null; }
    public RefereeResettable referee() { return packAvailable() ? controller.referee() : null; }
    public int bodyColor() { return appearance()!=null ? appearance().bodyColor() : 0xffffff; }
    public int playerNumber() { return appearance()!=null ? appearance().playerNumber() : 0; }
    @Override protected boolean canAddPassenger(Entity passenger) {
        return controlSource() != null && controlSource().permitsPassenger(passenger) && !hasPassengers();
    }
    @Override protected void removePassenger(Entity passenger) {
        super.removePassenger(passenger);
        if (controlSource() != null) controlSource().passengerRemoved(passenger);
    }
    @Override protected void updatePassengerPosition(Entity passenger, Entity.PositionUpdater updater) {
        if (hasPassenger(passenger)) updater.accept(passenger, getX(), getY()-standingHeight(), getZ());
    }
    @Override public Vec3d updatePassengerForDismount(LivingEntity passenger) {
        double d = packAvailable() ? controller.dismountOffset() : 1.2;
        for (double[] offset : new double[][]{{d,0},{-d,0},{0,d},{0,-d}}) {
            var at = new Vec3d(getX()+offset[0], getY()-standingHeight(), getZ()+offset[1]);
            if (getWorld().isSpaceEmpty(passenger, passenger.getBoundingBox().offset(at.subtract(passenger.getPos())))) return at;
        }
        return super.updatePassengerForDismount(passenger);
    }
    @Override public void tick() {
        if (getWorld().isClient && interpolationSteps > 0) {
            setPosition(getPos().lerp(interpolationTarget, 1.0/interpolationSteps));
            interpolationSteps--;
        }
        super.tick();
        if (packAvailable()) setBoundingBox(physicsBounds());
    }
    @Override public void updateTrackedPositionAndAngles(double x, double y, double z, float yaw, float pitch, int steps) {
        interpolationTarget = new Vec3d(x,y,z); interpolationSteps = Math.max(1, steps);
    }
    @Override public boolean isCollidable() { return false; }
    @Override public boolean canHit() { return true; }
    @Override protected void writeCustomDataToNbt(NbtCompound state) {
        if (packAvailable()) controller.save(state);
        else state.copyFrom(unavailableState);
        state.putString("robot", robotId());
        state.putString("motionProfile", dataTracker.get(MOTION));
        state.putString("pack", owningPack);
    }
    @Override protected void readCustomDataFromNbt(NbtCompound state) {
        configure(state.getString("robot"),state.getString("motionProfile"));
        owningPack = state.getString("pack");
        if (packAvailable()) controller.restore(state);
        else unavailableState = state.copy();
    }
}
