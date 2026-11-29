package dev.mujobots.controller.t2;

import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.controller.NativeBodyController;
import dev.mujobots.controller.t2.T2Pack;
import dev.mujobots.api.*;
import dev.mujobots.controller.t2.T2WalkController;
import dev.mujobots.controller.t2.T2RecoveryController;
import dev.mujocraft.world.PhysicsWorld;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseSynchronizer;
import dev.mujobots.render.PoseTimeline;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.server.world.ServerWorld;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Persistent participant; the server's shared MuJoCo scene owns all motion. */
public final class T2RobotController extends NativeBodyController implements RobotAppearance, RefereeResettable, LocomotionHandoff {
    /** Optional action admission does not initialize a provider's policy assets. */
    private final boolean SHOOT_AVAILABLE;
    private final RobotCapabilities capabilities;
    private RobotControlSource controlSource;
    private double headTargetYaw=Double.NaN,headTargetPitch=Double.NaN;
    private double observedHeadYaw,observedHeadPitch,observedYawRate;
    private RobotProprioception observedProprioception;
    private double[] previousAppliedWalk=new double[3];
    public boolean packAvailable() { return pack != null; }
    private final T2Pack pack;
    private final T2WalkController controller;
    private final BallSkill ballSkill;
    private NbtCompound savedBallSkill = new NbtCompound();
    private final T2RecoveryController recovery;
    private NbtCompound legacyActivity = new NbtCompound();
    private Vec3d refereeFeet;
    private float refereeYaw;
    private boolean shooting;
    private long shootInferences;
    private Vec3d physicsAnchor = Vec3d.ZERO;
    private int appearanceColor=0xffffff;
    private int appearanceNumber;
    private boolean replayPosePublished;

    public T2RobotController(RobotEntity entity, RobotDefinition definition) {
        super(entity, definition, .979);
        capabilities = definition.capabilities();
        pack = T2ControllerKind.pack(definition);
        controller = new T2WalkController(pack);
        SHOOT_AVAILABLE = BallSkills.installed().provider(definition.id()).isPresent();
        ballSkill = SHOOT_AVAILABLE ? BallSkills.installed().provider(definition.id()).orElseThrow().create(definition) : null;
        recovery = new T2RecoveryController(pack);
    }
    /** Cosmetic metadata is per entity; shared GPU materials remain immutable. Zero hides the number. */
    @Override public void appearance(int rgb,int number) {
        appearanceColor=rgb&0xffffff;appearanceNumber=Math.max(0,number);
    }
    @Override public int bodyColor(){return appearanceColor;}
    @Override public int playerNumber(){return appearanceNumber;}
    /** Legacy scene task state is opaque here; MineArena owns migration and subsequent supervision. */
    public NbtCompound legacyActivity(){return legacyActivity.copy();}
    public void clearLegacyActivity(){legacyActivity=new NbtCompound();}
    /** Explicit referee setup placement, applied at the next native boundary. Never used by get-up. */
    @Override public void refereeReset(Vec3d feet,float yaw) {
        if(getWorld().isClient)throw new IllegalStateException("Referee placement belongs to the server");
        refereeFeet=feet;refereeYaw=yaw;
    }
    public void spawnAt(Vec3d feet, float yaw) {
        setPosition(feet.add(0, .979, 0));
        spawnYaw = yaw;
        setBoundingBox(physicsBounds());
    }
    @Override protected String[] localBodies() { return pack.bodies; }
    @Override public RobotModel model() {
        if (model == null) {
            model = new RobotModel("robot_" + getUuidAsString().replace('-', '_') + "_", pack.modelPath(), "trunk");
            jointNames = pack.qualify(model.prefix(), pack.joints);
            bodyNames = pack.qualify(model.prefix(), pack.bodies);
        }
        return model;
    }
    @Override public Box physicsBounds() {
        return bounds != null ? bounds : new Box(getX() - .7, getY() - 1.05, getZ() - .7, getX() + .7, getY() + .65, getZ() + .7);
    }
    @Override public void initialize(PhysicsBackend physics, Vec3d anchor) {
        physicsAnchor=anchor;
        model();
        if (savedNative.length > 0) {
            physics.restore(savedNative);
            rootState = physics.state(model.qualified("trunk"));
        } else {
            physics.jointPositions(jointNames, pack.defaults);
            double angle = Math.toRadians(-spawnYaw - 90);
            rootState[3] = Math.cos(angle / 2); rootState[4] = 0; rootState[5] = 0; rootState[6] = Math.sin(angle / 2);
        }
        // Native snapshots are relative to the old anchor. Entity position is absolute.
        double[] p = Frames.toMujoco(getX() - anchor.x, getY() - anchor.y, getZ() - anchor.z);
        System.arraycopy(p, 0, rootState, 0, 3);
        physics.setState(model.qualified("trunk"), rootState);
    }
    @Override public void beforeStep(PhysicsBackend physics, long substep) {
        long priorPolicySteps = policySteps();
        if(refereeFeet!=null) {
            double[] p=Frames.toMujoco(refereeFeet.x-physicsAnchor.x,refereeFeet.y+.979-physicsAnchor.y,refereeFeet.z-physicsAnchor.z);
            double angle=Math.toRadians(-refereeYaw-90);
            double[] placed={p[0],p[1],p[2],Math.cos(angle/2),0,0,Math.sin(angle/2),0,0,0,0,0,0};
            physics.setState(model.qualified("trunk"),placed);
            physics.jointPositions(jointNames,pack.defaults);
            physics.jointVelocities(jointNames,new double[31]);
            stopShoot();controller.resetAfterRecovery();recovery.reset();refereeFeet=null;previousAppliedWalk=new double[3];
        }
        double[] q = physics.jointPositions(jointNames), dq = physics.jointVelocities(jointNames);
        observedHeadYaw=q[0];observedHeadPitch=q[1];
        // Reuse the controller's existing FK query rather than adding another
        // evaluation for display sampling.
        boolean capture=substep%5==0;
        double[] pose = physics.bodyPoses(capture?bodyNames:new String[] {model.qualified("trunk")});
        if(capture) poses.capture(captureFrame(physics.state(model.qualified("trunk")),pose,physicsAnchor,substep));
        double[] orientation=Arrays.copyOfRange(pose,3,7),gyro=physics.sensor(model.qualified("angular-velocity"));
        observedYawRate=gyro[2];
        captureProprioception(physics,q,dq,orientation);
        observedYawRate=observedProprioception.bodyGyro()[2];
        if(capabilities.recovery())recovery.observe(orientation,gyro);
        if(controlSource==null&&recovery.status().available()
            &&getWorld() instanceof ServerWorld server&&server.getGameRules().getBoolean(dev.mujobots.MujoBots.AUTO_GET_UP))recovery.request();
        if(recovery.consumeHandoff()){stopShoot();controller.resetAfterRecovery();}
        if(recovery.status().ownsBody()){stopShoot();controller.command(0,0,0);}
        if(controlSource!=null) {
            headTargetYaw=headTargetPitch=Double.NaN;
            double[] root=physics.state(model.qualified("trunk"));
            RobotObservation observation=observe(root,physicsAnchor,substep,physics.time(),q);
            controlSource.beforeStep(new RobotControlContext(observation,id -> {
                if(!(getWorld() instanceof ServerWorld world) || !(world.getEntity(id) instanceof FootballBallEntity ball)) return null;
                double[] b=physics.state(ball.bodyName());
                double[] pos=Frames.toMinecraft(b[0],b[1],b[2]),vel=Frames.toMinecraft(b[7],b[8],b[9]);
                return new BallObservation(id,new Vec3d(pos[0]+physicsAnchor.x,pos[1]+physicsAnchor.y,pos[2]+physicsAnchor.z),new Vec3d(vel[0],vel[1],vel[2]));
            },v -> {if(!recovery.status().ownsBody()){stopShoot();controller.command(v[0],v[1],v[2]);}},v -> {
                var limits=capabilities();
                headTargetYaw=Math.clamp(v[0],limits.minimumHeadYaw(),limits.maximumHeadYaw());
                headTargetPitch=Math.clamp(v[1],limits.minimumHeadPitch(),limits.maximumHeadPitch());
            },(id,heading,speed) -> {
                if(!SHOOT_AVAILABLE||recovery.status().ownsBody()||!RobotCommandRules.ballTaskAllowed(getUuid()))return;
                if(!(getWorld() instanceof ServerWorld world)||!(world.getEntity(id) instanceof FootballBallEntity ball)) return;
                ball.observeFeet(this);
                ball.sampleFootContacts(physics);
                double[] b=physics.state(ball.bodyName());double dx=b[0]-root[0],dy=b[1]-root[1],yaw=observation.yaw();
                startShoot();ballSkill.command(Math.cos(yaw)*dx+Math.sin(yaw)*dy,-Math.sin(yaw)*dx+Math.cos(yaw)*dy,true,
                    Math.atan2(Math.sin(heading-yaw),Math.cos(heading-yaw)),
                    Math.clamp(speed,capabilities().minimumShotSpeed(),capabilities().maximumShotSpeed()),0);
            },this::requestRecovery));
        }
        if(!RobotCommandRules.motionAllowed(getUuid())||!RobotCommandRules.ballTaskAllowed(getUuid())&&shooting) {
            stopShoot();controller.command(0,0,0);
        }
        double[] torque;
        if(recovery.status().ownsBody()) {
            torque=recovery.substep(q,dq,orientation,gyro);
        } else if(shooting) {
            controller.observeInactive(q,dq,orientation,gyro,ballSkill.targets());
            long previous=ballSkill.policySteps();
            torque=ballSkill.substep(q,dq,orientation,gyro);
            shootInferences+=ballSkill.policySteps()-previous;
        } else torque=controller.substep(q,dq,orientation,gyro);
        if(controlSource!=null && !recovery.status().ownsBody() && Double.isFinite(headTargetYaw)) {
            torque[0]=Math.clamp(pack.kp[0]*(headTargetYaw-q[0])-pack.kd[0]*dq[0],-22,22);
            torque[1]=Math.clamp(pack.kp[1]*(headTargetPitch-q[1])-pack.kd[1]*dq[1],-22,22);
        }
        physics.controls(jointNames, torque);
        if (policySteps() != priorPolicySteps || recovery.status().ownsBody() && recovery.controlStep())
            dev.mujobots.recording.RobotRecordings.capture(this, physics, substep);
        previousAppliedWalk=shooting||recovery.status().ownsBody()?new double[3]:controller.command();
        if(controlSource!=null) controlSource.controlsApplied(substep);
        physicsSteps++;
    }
    @Override public void afterTick(PhysicsBackend physics, Vec3d anchor) {
        long endStep = finishBodyTick(physics,anchor,.3);
        // Terminal callbacks carry sensors from this solved boundary, not the
        // preceding beforeStep. bodyVelocity refreshes current kinematics/velocity;
        // sensor() alone would return mj_step's earlier sensordata.
        double[] q=physics.jointPositions(jointNames),dq=physics.jointVelocities(jointNames);
        captureProprioception(physics,q,dq,Arrays.copyOfRange(rootState,3,7));
        observedYawRate=observedProprioception.bodyGyro()[2];observedHeadYaw=q[0];observedHeadPitch=q[1];
        if(controlSource!=null) controlSource.afterTick(observe(rootState,anchor,endStep,physics.time(),q));
        entity.velocityDirty = true;
    }
    @Override protected void decoratePoses(NbtCompound batch) {
        batch.putInt("appearanceColor",appearanceColor);batch.putInt("appearanceNumber",appearanceNumber);
    }
    @Override protected boolean publishBodyPoses() {
        if("record".equals(System.getProperty("minepilot.replayPromo"))&&replayPosePublished)return false;
        replayPosePublished=true;return true;
    }
    private void captureProprioception(PhysicsBackend physics,double[] q,double[] dq,double[] orientation) {
        // Preserve existing WALK/recovery gyro inputs. This additional AO snapshot
        // derives current body angular velocity from freshly evaluated kinematics.
        double[] velocity=physics.bodyVelocity(model.qualified("trunk"));
        double w=orientation[0],x=orientation[1],y=orientation[2],z=orientation[3];
        double gx=velocity[3],gy=velocity[4],gz=velocity[5];
        double[] gyro={
            (1-2*(y*y+z*z))*gx+2*(x*y+w*z)*gy+2*(x*z-w*y)*gz,
            2*(x*y-w*z)*gx+(1-2*(x*x+z*z))*gy+2*(y*z+w*x)*gz,
            2*(x*z+w*y)*gx+2*(y*z-w*x)*gy+(1-2*(x*x+y*y))*gz};
        // Inverse root orientation applied to world-down, as in AO training.
        observedProprioception=new RobotProprioception(gyro,new double[]{
            -2*(x*z-w*y),-2*(y*z+w*x),-(1-2*(x*x+y*y))},q,dq,previousAppliedWalk);
    }
    @Override public RobotCapabilities capabilities() {return RobotSpeedLimits.apply(definition,capabilities);}
    @Override public RobotControlSource controlSource() {return controlSource;}
    @Override public RobotRecoveryStatus recoveryStatus() {
        if(!packAvailable())return new RobotRecoveryStatus(RobotRecoveryStatus.State.READY,false,false,"",0,"needs MujoBots T2 pack");
        if(!getWorld().isClient)return recovery.status();
        return new RobotRecoveryStatus(RobotRecoveryStatus.State.READY,false,false,"",0,"Recovery status is server-owned; enter with MinePilot to view it");
    }
    @Override public boolean requestRecovery(){return capabilities.recovery()&&packAvailable()&&!getWorld().isClient&&recovery.request();}
    /** Server-side recovery state for commands and diagnostics. */
    public RobotRecoveryStatus serverRecoveryStatus(){return recoveryStatus();}
    @Override public boolean claimControl(RobotControlSource source) {
        if(!packAvailable() || source==null || controlSource!=null) return false;
        stopShoot();controller.command(0,0,0);controlSource=source;return true;
    }
    @Override public void releaseControl(String reason) {
        RobotControlSource previous=controlSource;controlSource=null;headTargetYaw=headTargetPitch=Double.NaN;
        if(previous!=null) {stopShoot();controller.command(0,0,0);previous.released(reason);}
    }
    @Override public RobotObservation observation() {
        long step=getWorld() instanceof ServerWorld world?PhysicsWorld.get(world).substeps():0;
        return observe(rootState,physicsAnchor,step,step*.002,new double[]{observedHeadYaw,observedHeadPitch});
    }
    private RobotObservation observe(double[] root,Vec3d anchor,long step,double time,double[] joints) {
        observedHeadYaw=joints[0];observedHeadPitch=joints[1];
        return observeBody(root,anchor,step,time,joints[0],joints[1],observedYawRate,observedProprioception);
    }
    @Override public double dismountOffset() { return 1.3; }
    @Override public long policySteps() { return packAvailable()?controller.policySteps()+shootInferences+recovery.status().policySteps():0; }
    @Override public dev.mujobots.recording.RecordingLayout recordingLayout() {
        return new dev.mujobots.recording.RecordingLayout(pack.manifest, pack.joints.clone(), pack.bodies.clone());
    }
    @Override public double[] lastPolicyAction() {
        return recovery.status().ownsBody() ? recovery.lastAction() : shooting ? ballSkill.lastAction() : controller.lastAction();
    }
    @Override public String recordingPolicy() {
        return recovery.status().ownsBody() ? "T2_RECOVERY_" + recovery.status().state() + "_" + recovery.status().variant()
            : shooting ? ballSkill.modeLabel() : "T2_WALK";
    }
    @Override public long ballSkillPolicySteps() { return shootPolicySteps(); }
    @Override public double[] walkCommand() { return packAvailable()?controller.command():new double[3]; }
    @Override public void stopMotion() { if(!packAvailable())return;stopShoot(); controller.command(0,0,0); }
    @Override public boolean ballSkillActive() { return shooting; }
    @Override public double standingHeight() { return .979; }
    @Override public String rootBody() { return "trunk"; }
    @Override public String viewBody() { return "head_pitch_link"; }
    @Override public double[] viewOffset() { return new double[]{.045,.035,0}; }
    @Override public List<String> footBodies() {
        return List.of(model().qualified("left_ankle_roll_link"),model().qualified("right_ankle_roll_link"));
    }
    public NbtCompound controllerState() { return controller.save(); }
    public T2WalkController controller() { return controller; }
    /** @return the installed ball skill, or null when no provider is installed. */
    public BallSkill ballSkill() {return ballSkill;}
    public long shootPolicySteps() {return ballSkill==null?0:ballSkill.policySteps();}
    public boolean shooting() {return shooting;}
    public void startShoot() {
        if(ballSkill==null||recovery.status().ownsBody())return;
        if(!shooting) {ballSkill.begin(new BallSkill.Handoff(controller.countdown(),controller.targets()));shooting=true;}
    }
    public void stopShoot() {
        if(shooting) {ballSkill.stop();controller.resumeAfterSkill(ballSkill.targets(),ballSkill.countdown());shooting=false;}
    }
    @Override public PoseTimeline.Sample renderSample(float delta) {
        if(!packAvailable())return null;
        if ("render".equals(System.getProperty("minepilot.replayPromo"))) {
            float[] links = new float[pack.bodies.length * 7];
            for (int i = 0; i < pack.bodies.length; i++) links[i * 7 + 3] = 1;
            double x = getX(), y = getY(), z = getZ();
            return new PoseTimeline.Sample(getWorld().getTime() + delta, 0, 0, 0, x, y, z, links);
        }
        return poses.sample(getWorld(),getUuid(),delta);
    }
    @Override public void acceptPoses(NbtCompound poseBatch) {
            if(poseBatch==null)return;
            if(poseBatch.contains("appearanceColor"))appearanceColor=poseBatch.getInt("appearanceColor");
            if(poseBatch.contains("appearanceNumber"))appearanceNumber=poseBatch.getInt("appearanceNumber");
            poses.accept(getWorld(),getUuid(),poseBatch);
    }
    @Override public void save(NbtCompound nbt) {
        saveBody(nbt);nbt.put("controller", controller.save());
        if(ballSkill!=null) nbt.put("shootController",ballSkill.save());
        else if(!savedBallSkill.isEmpty()) nbt.put("shootController",savedBallSkill.copy());
        nbt.putBoolean("shooting",shooting);
        nbt.putLong("shootInferences",shootInferences);
        nbt.put("recovery",recovery.save());NbtCompound appearance=new NbtCompound();appearance.putInt("color",appearanceColor);appearance.putInt("number",appearanceNumber);nbt.put("appearance",appearance);
        if(!legacyActivity.isEmpty())nbt.put("footballTask",legacyActivity.copy());
    }
    @Override public void restore(NbtCompound nbt) {
        restoreBody(nbt);
        if (nbt.contains("controller")) controller.restore(nbt.getCompound("controller"));
        savedBallSkill=nbt.getCompound("shootController").copy();
        if(ballSkill!=null&&nbt.contains("shootController")) ballSkill.restore(savedBallSkill);
        shooting=ballSkill!=null&&nbt.getBoolean("shooting");shootInferences=nbt.getLong("shootInferences");
        if(nbt.contains("recovery"))recovery.restore(nbt.getCompound("recovery"));
        if(nbt.contains("appearance")){NbtCompound appearance=nbt.getCompound("appearance");appearanceColor=appearance.contains("color")?appearance.getInt("color"):0xffffff;appearanceNumber=appearance.getInt("number");}
        legacyActivity=nbt.contains("footballTask")?nbt.getCompound("footballTask").copy():new NbtCompound();
        if(nbt.getBoolean("externalControlled")) {stopShoot();controller.command(0,0,0);}

    }
    @Override public void walk(double forward, double left, double turn) { stopShoot(); controller.command(forward,left,turn); }
    @Override public void startBallSkill() { startShoot(); }
    @Override public void stopBallSkill() { stopShoot(); }
    @Override public int controlCountdown() { return controller.countdown(); }
    @Override public double[] controlTargets() { return controller.targets(); }
    @Override public NbtCompound locomotionState() { return controller.save(); }
    @Override public void restoreLocomotion(NbtCompound state) { controller.restore(state); }
    @Override public LocomotionHandoff handoff() { return this; }
    @Override public RobotAppearance appearance() { return this; }
    @Override public RefereeResettable referee() { return this; }
    /** Total body mass from the bundled MJCF (41.63 kg, summed body_mass). */
    @Override public double impulseMass() { return 41.63; }

}
