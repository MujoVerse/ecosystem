package dev.mujobots.entity;

import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.football.ArenaBallResistance;
import dev.mujocraft.world.PhysicsWorld;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseSynchronizer;
import dev.mujobots.render.PoseTimeline;
import net.minecraft.server.world.ServerWorld;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Reference Arena ball; all post-spawn movement comes from the shared contact solver. */
public final class FootballBallEntity extends Entity implements PhysicsParticipant {
    public static final double RADIUS = .1;
    private static final TrackedData<String> POSES = DataTracker.registerData(FootballBallEntity.class,TrackedDataHandlerRegistry.STRING);
    private RobotModel model;
    private byte[] saved = new byte[0];
    private double[] motion = new double[]{0,0,0,1,0,0,0,0,0,0,0,0,0};
    private Vec3d interpolationTarget = Vec3d.ZERO;
    private int interpolationSteps;
    private final PoseSynchronizer poses = new PoseSynchronizer();
    private String[] feet = new String[0];
    private Vec3d refereePlacement;
    private UUID lastTouchRobot;
    private double lastTouchTime=-1;
    /** Explicit referee restart placement, applied to native state on the next integration boundary. */
    public void refereePlace(Vec3d center){if(getWorld().isClient)throw new IllegalStateException("Server referee only");refereePlacement=center;}
    public UUID lastTouchRobot(){return lastTouchRobot;}
    public double lastTouchTime(){return lastTouchTime;}
    private UUID observedRobot;
    private double footImpulse, maximumFootForce, firstFootContactTime = -1;
    private double lastSampleTime=Double.NaN, lastFootContactSolveTime=-1;
    private boolean replayPosePublished;

    public FootballBallEntity(EntityType<? extends FootballBallEntity> type, World world) {
        super(type, world); noClip = true; setNoGravity(true);
    }
    @Override protected void initDataTracker(DataTracker.Builder builder) { builder.add(POSES,""); }
    @Override public UUID physicsId() { return getUuid(); }
    @Override public RobotModel model() {
        if (model == null) model = new RobotModel("ball_"+getUuidAsString().replace('-','_')+"_", extract(), "ball");
        return model;
    }
    public String bodyName() { return model().qualified("ball"); }
    /** Foot-ball contact accounting follows one robot at a time, using its declared foot bodies. */
    public void observeFeet(PhysicalRobot robot) {
        UUID id=robot.physicsId();
        if(id.equals(observedRobot)&&feet.length>0)return;
        observedRobot=id;
        feet=robot.footBodies().toArray(String[]::new);
    }
    @Override public Box physicsBounds() { return new Box(getX()-RADIUS,getY()-RADIUS,getZ()-RADIUS,getX()+RADIUS,getY()+RADIUS,getZ()+RADIUS); }
    @Override public void initialize(PhysicsBackend physics, Vec3d anchor) {
        if (saved.length > 0) { physics.restore(saved); motion = physics.state(bodyName()); }
        double[] p = Frames.toMujoco(getX()-anchor.x,getY()-anchor.y,getZ()-anchor.z);
        System.arraycopy(p,0,motion,0,3);
        physics.setState(bodyName(),motion);
    }
    @Override public void beforeStep(PhysicsBackend physics, long substep) {
        if(refereePlacement!=null){
            Vec3d anchor=PhysicsWorld.get((ServerWorld)getWorld()).anchor();
            double[] p=Frames.toMujoco(refereePlacement.x-anchor.x,refereePlacement.y-anchor.y,refereePlacement.z-anchor.z);
            physics.setState(bodyName(),new double[]{p[0],p[1],p[2],1,0,0,0,0,0,0,0,0,0});
            refereePlacement=null;
        }
        double[] state=physics.state(bodyName());
        if(substep%5==0) poses.capture(captureFrame(state,PhysicsWorld.get((ServerWorld)getWorld()).anchor(),substep));
        physics.externalWrench(bodyName(),ArenaBallResistance.force(state[7],state[8]));
        sampleFootContacts(physics);
        if(getWorld() instanceof ServerWorld world)for(Entity robot:world.getOtherEntities(this,getBoundingBox().expand(2),e->e instanceof PhysicalRobot&&e.squaredDistanceTo(this)<4)) {
            RobotModel body=((PhysicalRobot)robot).model();
            double[] wrench=physics.contactWrenchBetween(bodyName(),body.qualified(body.rootBody()));
            if(wrench[0]*wrench[0]+wrench[1]*wrench[1]+wrench[2]*wrench[2]>1){lastTouchRobot=robot.getUuid();lastTouchTime=Math.max(0,physics.time()-physics.timestep());}
        }
    }
    /** Idempotent per solve: task baselines do not depend on participant registration order. */
    public void sampleFootContacts(PhysicsBackend physics) {
        double sampleTime=physics.time();
        if(Double.doubleToLongBits(sampleTime)==Double.doubleToLongBits(lastSampleTime)) return;
        lastSampleTime=sampleTime;
        if (observedRobot!=null && getWorld() instanceof ServerWorld world) {
            Entity robot=world.getEntity(observedRobot);
            if (!(robot instanceof PhysicalRobot physical) || robot.isRemoved()) {
                feet=new String[0]; observedRobot=null;
            } else if(feet.length==0) observeFeet(physical);
        }
        for (String foot : feet) {
            double[] wrench = physics.contactWrenchBetween(bodyName(),foot);
            double force = Math.sqrt(wrench[0]*wrench[0]+wrench[1]*wrench[1]+wrench[2]*wrench[2]);
            if (force > 1) {
                double solvedAt=Math.max(0,sampleTime-physics.timestep());
                if (firstFootContactTime < 0) firstFootContactTime = solvedAt;
                lastFootContactSolveTime=solvedAt;
                maximumFootForce = Math.max(maximumFootForce,force);
                footImpulse += force*physics.timestep();
            }
        }
    }
    @Override public void afterTick(PhysicsBackend physics, Vec3d anchor) {
        motion = physics.state(bodyName());
        double[] p = Frames.toMinecraft(motion[0],motion[1],motion[2]);
        setPosition(p[0]+anchor.x,p[1]+anchor.y,p[2]+anchor.z);
        long endStep=PhysicsWorld.get((ServerWorld)getWorld()).substeps();
        poses.capture(captureFrame(motion,anchor,endStep));
        if (!"record".equals(System.getProperty("minepilot.replayPromo")) || !replayPosePublished) {
            dataTracker.set(POSES,PoseSynchronizer.encode(poses.batch(endStep,getWorld().getTime())));
            replayPosePublished = true;
        }
        saved = physics.snapshot(model().prefix());
        setBoundingBox(physicsBounds()); velocityDirty = true;
    }
    public double footImpulse() { return footImpulse; }
    public double maximumFootForce() { return maximumFootForce; }
    public double firstFootContactTime() { return firstFootContactTime; }
    public double lastFootContactSolveTime() {return lastFootContactSolveTime;}
    public double[] nativeMotion() { return motion.clone(); }
    private PhysicsPoseFrame captureFrame(double[] state,Vec3d anchor,long step) {
        double[] position=Frames.toMinecraft(state[0],state[1],state[2]);
        double[] q=Frames.quaternionToMinecraft(state[3],state[4],state[5],state[6]);
        return new PhysicsPoseFrame(step,position[0]+anchor.x,position[1]+anchor.y,position[2]+anchor.z,
            new float[]{0,0,0,(float)q[0],(float)q[1],(float)q[2],(float)q[3]});
    }
    public PoseTimeline.Sample renderSample(float delta) {
        if ("render".equals(System.getProperty("minepilot.replayPromo"))) {
            return new PoseTimeline.Sample(getWorld().getTime() + delta, 0, 0, 0,
                getX(), getY(), getZ(), new float[]{0, 0, 0, 1, 0, 0, 0});
        }
        return poses.sample(getWorld(),getUuid(),delta);
    }
    public List<PhysicsPoseFrame> renderFrames() { return poses.frames(); }
    @Override public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (POSES.equals(data)) {
            NbtCompound payload=PoseSynchronizer.decode(dataTracker.get(POSES));
            if(payload!=null) poses.accept(getWorld(),getUuid(),payload);
        }
    }
    @Override public void tick() {
        if (getWorld().isClient) {
            if (interpolationSteps > 0) {
                setPosition(getPos().lerp(interpolationTarget,1.0/interpolationSteps)); interpolationSteps--;
            }
        }
        super.tick(); setBoundingBox(physicsBounds());
    }
    @Override public void updateTrackedPositionAndAngles(double x,double y,double z,float yaw,float pitch,int steps) {
        interpolationTarget = new Vec3d(x,y,z); interpolationSteps=Math.max(1,steps);
    }
    @Override public boolean isCollidable() { return false; }
    @Override public boolean canHit() { return true; }
    @Override protected void writeCustomDataToNbt(NbtCompound nbt) {
        if(lastTouchRobot!=null)nbt.putUuid("lastTouchRobot",lastTouchRobot);nbt.putDouble("lastTouchTime",lastTouchTime);
        nbt.putByteArray("native",saved); nbt.putDouble("footImpulse",footImpulse);
        nbt.putDouble("maximumFootForce",maximumFootForce); nbt.putDouble("firstFootContactTime",firstFootContactTime);
        if(observedRobot!=null) nbt.putUuid("observedRobot",observedRobot);
        nbt.putDouble("lastFootContactSolveTime",lastFootContactSolveTime);
    }
    @Override protected void readCustomDataFromNbt(NbtCompound nbt) {
        lastTouchRobot=nbt.containsUuid("lastTouchRobot")?nbt.getUuid("lastTouchRobot"):null;lastTouchTime=nbt.contains("lastTouchTime")?nbt.getDouble("lastTouchTime"):-1;
        model=null; saved=nbt.getByteArray("native"); footImpulse=nbt.getDouble("footImpulse");
        maximumFootForce=nbt.getDouble("maximumFootForce"); firstFootContactTime=nbt.contains("firstFootContactTime")?nbt.getDouble("firstFootContactTime"):-1;
        observedRobot=nbt.containsUuid("observedRobot")?nbt.getUuid("observedRobot"):null; feet=new String[0];
        lastFootContactSolveTime=nbt.contains("lastFootContactSolveTime")?nbt.getDouble("lastFootContactSolveTime"):-1;
        lastSampleTime=Double.NaN;
    }
    private static Path extract() {
        Path p=FabricLoader.getInstance().getGameDir().resolve(".mujobots/models/football/ball.xml");
        try (var input=FootballBallEntity.class.getClassLoader().getResourceAsStream("assets/mujobots/football/ball.xml")) {
            if (input==null) throw new IOException("Missing Arena ball model");
            byte[] data=input.readAllBytes(); Files.createDirectories(p.getParent());
            if (!Files.isRegularFile(p)||!Arrays.equals(data,Files.readAllBytes(p))) Files.write(p,data);
            return p;
        } catch(IOException failure) {throw new IllegalStateException("Cannot extract Arena ball",failure);}
    }
}
