package dev.mujobots.controller.g1;

import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.world.PhysicsWorld;
import dev.mujobots.api.*;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.controller.NativeBodyController;
import dev.mujobots.controller.g1.G1Math;
import dev.mujobots.controller.g1.G1Pack;
import dev.mujobots.controller.g1.G1SonicController;
import dev.mujobots.controller.g1.G1AmpController;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseSynchronizer;
import dev.mujobots.render.PoseTimeline;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.nio.file.Path;

/** A real G1 articulated participant in the same native contact scene as the ball. */
public final class G1RobotController extends NativeBodyController implements RobotDribble, LocomotionHandoff,RefereeResettable {
    public boolean packAvailable() { return pack != null; }
    private final G1Pack pack;
    private G1SonicController controller;
    private NbtCompound savedController=new NbtCompound();
    private G1AmpController amp;
    private NbtCompound savedAmp=new NbtCompound();
    private String ampBundle="";
    private boolean ampRequested,ampWasActive;
    private BallObservation ampBall;
    private Vec3d ampDirection=Vec3d.ZERO;
    private double ampFloorHeight,ampTargetSpeed;
    private RobotControlSource controlSource;
    private Vec3d anchor=Vec3d.ZERO;
    private RobotProprioception proprioception;
    /** A driver's held WALK must not outlive the session that set it. */
    private boolean clearExternalCommand;
    private Vec3d refereeFeet;
    private float refereeYaw;

    public G1RobotController(RobotEntity entity, RobotDefinition definition) {super(entity,definition,.76);pack=G1ControllerKind.pack(definition);}
    @Override protected String[] localBodies(){return pack.bodies;}
    public void spawnAt(Vec3d feet,float yaw){setPosition(feet.add(0,initialRootHeight(),0));spawnYaw=yaw;setBoundingBox(physicsBounds());}
    @Override public RefereeResettable referee(){return this;}
    @Override public void refereeReset(Vec3d feet,float yaw) {
        if(getWorld().isClient)throw new IllegalStateException("Referee placement belongs to the server");
        refereeFeet=feet;refereeYaw=yaw;
    }
    /** Select a fixed physical plant before spawning; it never changes during policy handoff. */
    public void configureAmp(Path bundle) {
        if(model!=null||physicsSteps>0||savedNative.length>0)throw new IllegalStateException("Select the G1 plant before physics initialization");
        ampBundle=bundle.toAbsolutePath().normalize().toString();amp=null;savedAmp=new NbtCompound();
        amp();
    }
    private G1AmpController amp() {
        if(getWorld().isClient)throw new IllegalStateException("G1 AMP belongs to the server");
        if(ampBundle.isEmpty())throw new IllegalStateException("This G1 has no AMP plant bundle");
        if(amp==null){amp=new G1AmpController(Path.of(ampBundle));
            if(!Arrays.equals(pack.joints,amp.jointNames())||!Arrays.equals(pack.bodies,amp.bodyNames()))throw new IllegalArgumentException("AMP joint/render order must match this G1 package");
            amp.restore(savedAmp);savedAmp=new NbtCompound();}
        return amp;
    }
    private double initialRootHeight(){return ampBundle.isEmpty()?pack.rootHeight:amp().initialRootHeight();}
    public String ampBundlePath(){return ampBundle;}
    public boolean ampActive(){return ampWasActive;}
    public long ampPolicySteps(){return amp==null?savedAmp.getLong("inferenceSteps"):amp.inferenceSteps();}
    public void requestAmpDribble(BallObservation ball,Vec3d worldDirection,double targetSpeed,double floorHeight) {
        amp();ampBall=ball;ampDirection=worldDirection;ampTargetSpeed=targetSpeed;ampFloorHeight=floorHeight;ampRequested=true;
    }
    public G1SonicController controller() {
        if(getWorld().isClient)throw new IllegalStateException("G1 inference belongs to the server");
        if(controller==null){controller=new G1SonicController(pack);controller.restore(savedController);savedController=new NbtCompound();
            if(clearExternalCommand){controller.stop();clearExternalCommand=false;}}
        return controller;
    }
    @Override public RobotModel model() {
        if(model==null){model=new RobotModel("g1_"+getUuidAsString().replace('-','_')+"_",ampBundle.isEmpty()?pack.modelPath():amp().modelPath(),"pelvis");
            jointNames=pack.qualify(model.prefix(),pack.joints);bodyNames=pack.qualify(model.prefix(),pack.bodies);}
        return model;
    }
    @Override public Box physicsBounds(){return bounds!=null?bounds:new Box(getX()-.75,getY()-(pack==null?.76:getWorld().isClient?pack.rootHeight:initialRootHeight())-.15,getZ()-.75,getX()+.75,getY()+.8,getZ()+.75);}
    @Override public void initialize(PhysicsBackend physics,Vec3d origin) {
        anchor=origin;model();
        if(savedNative.length>0){physics.restore(savedNative);rootState=physics.state(model.qualified("pelvis"));}
        else {physics.jointPositions(jointNames,ampBundle.isEmpty()?pack.defaults:amp().initialJointPositions());double yaw=Math.toRadians(-spawnYaw-90);
            double[] rotation=G1Math.multiply(G1Math.yawQuaternion(yaw),ampBundle.isEmpty()?new double[]{1,0,0,0}:amp().initialRootQuaternion());System.arraycopy(rotation,0,rootState,3,4);}
        double[] position=Frames.toMujoco(getX()-origin.x,getY()-origin.y,getZ()-origin.z);
        System.arraycopy(position,0,rootState,0,3);physics.setState(model.qualified("pelvis"),rootState);
    }
    @Override public void afterRebuild(PhysicsBackend physics,Vec3d origin){anchor=origin;}
    @Override public void beforeStep(PhysicsBackend physics,long substep) {
        long priorPolicySteps = policySteps();
        if(refereeFeet!=null) {
            var p=Frames.toMujoco(refereeFeet.x-anchor.x,refereeFeet.y+initialRootHeight()-anchor.y,refereeFeet.z-anchor.z);
            var rotation=G1Math.multiply(G1Math.yawQuaternion(Math.toRadians(-refereeYaw-90)),ampBundle.isEmpty()?new double[]{1,0,0,0}:amp().initialRootQuaternion());
            rootState=new double[13];System.arraycopy(p,0,rootState,0,3);System.arraycopy(rotation,0,rootState,3,4);
            physics.setState(model.qualified("pelvis"),rootState);
            physics.jointPositions(jointNames,ampBundle.isEmpty()?pack.defaults:amp().initialJointPositions());
            physics.jointVelocities(jointNames,new double[pack.joints.length]);
            controller().stop();controller().resetHistoryForHandoff();ampRequested=ampWasActive=false;ampBall=null;
            if(amp!=null)amp.forceNextInference();
            savedNative=new byte[0];bounds=null;spawnYaw=refereeYaw;refereeFeet=null;
        }
        ampRequested=false;
        rootState=physics.state(model.qualified("pelvis"));
        double[] q=physics.jointPositions(jointNames),dq=physics.jointVelocities(jointNames);
        double[] rotation=Arrays.copyOfRange(rootState,3,7),gyro=Arrays.copyOfRange(rootState,10,13);
        captureProprioception(q,dq,rotation,gyro);
        if(substep%5==0)poses.capture(captureFrame(rootState,physics.bodyPoses(bodyNames),anchor,substep));
        if(controlSource!=null) {
            controlSource.beforeStep(new RobotControlContext(observe(rootState,substep,physics.time()),id -> {
                if(!(getWorld() instanceof ServerWorld world)||!(world.getEntity(id) instanceof FootballBallEntity ball))return null;
                ball.observeFeet(this);ball.sampleFootContacts(physics);
                double[] state=physics.state(ball.bodyName()),position=Frames.toMinecraft(state[0],state[1],state[2]),velocity=Frames.toMinecraft(state[7],state[8],state[9]);
                return new BallObservation(id,new Vec3d(position[0]+anchor.x,position[1]+anchor.y,position[2]+anchor.z),new Vec3d(velocity[0],velocity[1],velocity[2]));
            },v -> {ampRequested=false;controller().command(v[0],v[1],v[2]);},v -> {},(id,heading,speed) -> {
                // Accept the action only when the installed pack provides a shooting reference.
                if(!pack.hasReference("kick")||!RobotCommandRules.motionAllowed(getUuid())||!RobotCommandRules.ballTaskAllowed(getUuid()))return;
                if(!(getWorld() instanceof ServerWorld world)||!(world.getEntity(id) instanceof FootballBallEntity ball))return;
                ampRequested=false;ball.observeFeet(this);ball.sampleFootContacts(physics);controller().shoot(heading);
            }));
        }
        if(!RobotCommandRules.motionAllowed(getUuid())||(ampRequested||controller().shooting())&&!RobotCommandRules.ballTaskAllowed(getUuid())) {
            ampRequested=false;controller().stop();
        }
        double[] torque;
        if(ampRequested) {
            if(!ampWasActive)amp().forceNextInference();
            Vec3d at=ampBall.position(),velocity=ampBall.velocity();
            double[] ballPosition=Frames.toMujoco(at.x-anchor.x,at.y-anchor.y,at.z-anchor.z);
            double[] ballVelocity=Frames.toMujoco(velocity.x,velocity.y,velocity.z);
            double[] direction=Frames.toMujoco(ampDirection.x,0,ampDirection.z);
            torque=amp().substep(q,dq,rootState,physics.bodyVelocity(model.qualified("pelvis")),physics.bodyPoses(bodyNames),
                ballPosition,ballVelocity,ampFloorHeight-anchor.y,new double[]{direction[0],direction[1]},ampTargetSpeed);
        } else {
            if(ampWasActive)controller().resetHistoryForHandoff();
            torque=controller().substep(q,dq,rotation,gyro);
        }
        ampWasActive=ampRequested;
        physics.controls(jointNames,torque);
        if (policySteps() != priorPolicySteps)
            dev.mujobots.recording.RobotRecordings.capture(this, physics, substep);
        if(controlSource!=null)controlSource.controlsApplied(substep);
        physicsSteps++;
    }
    @Override public void afterTick(PhysicsBackend physics,Vec3d origin) {
        anchor=origin;long step=finishBodyTick(physics,origin,.28);
        captureProprioception(physics.jointPositions(jointNames),physics.jointVelocities(jointNames),Arrays.copyOfRange(rootState,3,7),Arrays.copyOfRange(rootState,10,13));
        if(controlSource!=null)controlSource.afterTick(observe(rootState,step,physics.time()));entity.velocityDirty=true;
    }
    private void captureProprioception(double[] q,double[] dq,double[] rotation,double[] gyro) {
        proprioception=new RobotProprioception(gyro,G1Math.inverseRotate(rotation,new double[]{0,0,-1}),q,dq,controller().command());
    }
    private RobotObservation observe(double[] root,long step,double time) {
        return observeBody(root,anchor,step,time,0,0,root[12],proprioception);
    }
    @Override public RobotObservation observation(){long step=getWorld() instanceof ServerWorld world?PhysicsWorld.get(world).substeps():0;return observe(rootState,step,step*.002);}
    @Override public RobotCapabilities capabilities(){return definition.capabilities();}
    @Override public RobotRecoveryStatus recoveryStatus(){return new RobotRecoveryStatus(RobotRecoveryStatus.State.READY,false,false,"",0,"G1 recovery is not installed");}
    @Override public boolean requestRecovery(){return false;}
    @Override public RobotControlSource controlSource(){return controlSource;}
    @Override public boolean claimControl(RobotControlSource source){if(!packAvailable()||source==null||controlSource!=null)return false;controller().stop();controlSource=source;return true;}
    @Override public void releaseControl(String reason){RobotControlSource prior=controlSource;controlSource=null;if(prior!=null){controller().stop();prior.released(reason);}}
    public void stopShoot(){if(!packAvailable())return;if(controller().shooting())controller().stop();}
    public boolean shooting(){return controller!=null&&controller.shooting();}
    @Override public dev.mujobots.recording.RecordingLayout recordingLayout() {
        return new dev.mujobots.recording.RecordingLayout(pack.manifest, pack.joints.clone(), pack.bodies.clone());
    }
    @Override public double[] lastPolicyAction(){return ampWasActive?amp().targets():controller().jointOrderedAction();}
    @Override public String recordingPolicy(){return ampWasActive?"G1_AMP_TARGET_RADIANS":"G1_SONIC";}
    @Override public com.google.gson.JsonObject recordingReference(){return ampWasActive?null:controller().recordingReference();}
    @Override public long policySteps(){return (controller==null?savedController.getLong("policySteps"):controller.policySteps())+ampPolicySteps();}
    @Override public long ballSkillPolicySteps(){return ampPolicySteps();}
    @Override public double[] walkCommand(){return packAvailable()?controller().command():new double[3];}
    @Override public void stopMotion(){if(!packAvailable())return;ampRequested=false;controller().stop();}
    @Override public boolean ballSkillActive(){return shooting()||ampWasActive;}
    @Override public double standingHeight(){if(!packAvailable())return .76;return getWorld().isClient?pack.rootHeight:initialRootHeight();}
    @Override public String rootBody(){return "pelvis";}
    /** The G1 head is rigid on the torso; there is no head joint to aim. */
    @Override public String viewBody(){return "torso_link";}
    @Override public double[] viewOffset(){return new double[]{.08,.38,0};}
    @Override public List<String> footBodies(){return List.of(model().qualified("left_ankle_roll_link"),model().qualified("right_ankle_roll_link"));}
    @Override public void save(NbtCompound nbt){saveBody(nbt);nbt.put("controller",controller==null?savedController:controller.save());
        if(refereeFeet!=null){nbt.putDouble("refereeX",refereeFeet.x);nbt.putDouble("refereeY",refereeFeet.y);nbt.putDouble("refereeZ",refereeFeet.z);nbt.putFloat("refereeYaw",refereeYaw);}
        if(!ampBundle.isEmpty()){nbt.putString("ampBundle",ampBundle);nbt.put("ampController",amp==null?savedAmp:amp.save());nbt.putBoolean("ampActive",ampWasActive);}}
    @Override public void restore(NbtCompound nbt){restoreBody(nbt);savedController=nbt.getCompound("controller").copy();controller=null;
        if(nbt.contains("refereeX")){refereeFeet=new Vec3d(nbt.getDouble("refereeX"),nbt.getDouble("refereeY"),nbt.getDouble("refereeZ"));refereeYaw=nbt.getFloat("refereeYaw");}
        ampBundle=nbt.getString("ampBundle");savedAmp=nbt.getCompound("ampController").copy();amp=null;ampWasActive=nbt.getBoolean("ampActive");ampRequested=false;
        clearExternalCommand=nbt.getBoolean("externalControlled");}
    @Override public void walk(double forward,double left,double turn) { controller().command(forward,left,turn); }
    @Override public void stopBallSkill() { stopShoot(); }
    @Override public NbtCompound locomotionState() { return controller().save(); }
    @Override public void restoreLocomotion(NbtCompound state) { controller().restore(state); }
    @Override public LocomotionHandoff handoff() { return this; }
    @Override public RobotDribble dribble() { return definition.dribble() ? this : null; }
    @Override public void forwardReference(String name) { controller().forwardReference(name); }
    @Override public void clearForwardPhase() { controller().clearForwardPhase(); }
    @Override public String currentReference() { return controller().currentReference(); }
    @Override public double referenceFrame() { return controller().referenceFrame(); }
    @Override public double worldHeading() { return controller().worldHeading(); }
    @Override public double phase(String name) {
        var reference=pack.reference(name);
        return currentReference().equals(name)?(referenceFrame()-reference.loopStart)%(reference.loopEnd-reference.loopStart)/(reference.loopEnd-reference.loopStart):-1;
    }
    @Override public void configurePlant(Path bundle) { configureAmp(bundle); }
    @Override public void request(BallObservation ball,Vec3d direction,double speed,double floor) { requestAmpDribble(ball,direction,speed,floor); }
    @Override public boolean active() { return ampActive(); }
    @Override public long inferences() { return ampPolicySteps(); }
    /** Total inertial mass of each pinned physical plant, including AMP's fixed head. */
    @Override public double impulseMass() { return ampBundle.isEmpty()?35.11:35.212142; }

}
