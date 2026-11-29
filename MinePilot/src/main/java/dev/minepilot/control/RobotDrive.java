package dev.minepilot.control;

import dev.mujobots.api.*;
import dev.mujobots.entity.FootballBallEntity;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Player supervisor for any {@link ControllableRobot} entity. All physical commands cross
 * MujoBots's semantic API and stay inside the robot's declared {@link RobotCapabilities}.
 */
public final class RobotDrive implements RobotControlSource {
    public enum Mode { MANUAL, CHASE, SHOOT, WATCH }
    private static final AtomicLong NEXT_SESSION=new AtomicLong(System.nanoTime());
    /** Look envelope used for steering when the robot has no head joint to aim. */
    private static final double LOOK_YAW=1.13446,LOOK_PITCH_DOWN=.436332,LOOK_PITCH_UP=-.349066;
    private final Entity body;
    private final ControllableRobot robot;
    private final ServerPlayerEntity owner;
    private final long session=NEXT_SESSION.incrementAndGet();
    private long requestedSequence=-1,appliedSequence=-1,lastInputTick;
    private long actionSequence=-1;
    private int action;
    private String actionResult="";
    private int keys;
    private Mode mode=Mode.MANUAL;
    private double headYaw,headPitch=.436332,speed=1.5,targetDistance,ballDistance=-1,shotHeading;
    private Vec3d target;
    private UUID ballId;
    private Double targetHeading;
    private DriveArrival arrival;
    private long taskSequence=-1,terminalSequence=-1;
    private String taskKind="",taskState="",taskPhase="",terminalResult="";
    private double headingError,stableSeconds;
    private boolean stalled;
    private boolean preciseArrival=true;
    private double quietSince=Double.NaN,motionStableSeconds;
    private double resultDistance,resultHeadingError,resultSpeed,resultYawRate,resultStableSeconds,resultNativeTime;
    private long resultSequence=-1;
    private DriveMath.Command command=new DriveMath.Command(0,0,0);
    private String feedback="";
    private boolean released;
    private NbtCompound status=new NbtCompound();
    public NbtCompound status() {return status.copy();}

    private RobotDrive(Entity body,ServerPlayerEntity owner) {
        this.body=body;this.robot=(ControllableRobot)body;this.owner=owner;lastInputTick=body.getWorld().getTime();
    }
    public static RobotDrive get(Entity robot) {
        return robot instanceof ControllableRobot controllable&&controllable.controlSource() instanceof RobotDrive source?source:null;
    }
    public static void register() {
        PayloadTypeRegistry.playC2S().register(DrivePayload.ID,DrivePayload.CODEC);
        PayloadTypeRegistry.playC2S().register(DrivePosePayload.ID,DrivePosePayload.CODEC);
        PayloadTypeRegistry.playC2S().register(DriveGoalPayload.ID,DriveGoalPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(DriveStatusPayload.ID,DriveStatusPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(DrivePayload.ID,(packet,context)-> {
            Entity robot=context.player().getServerWorld().getEntityById(packet.robotId());
            if(!(robot instanceof ControllableRobot)) return;
            RobotDrive drive=get(robot);
            if(drive!=null) drive.receive(context.player(),packet);
            else if(packet.action()==DrivePayload.LEAVE && context.player().getVehicle()==robot) context.player().stopRiding();
            else if(packet.action()==DrivePayload.MANUAL && packet.session()==0) acquire(robot,context.player());
        });
        ServerPlayNetworking.registerGlobalReceiver(DrivePosePayload.ID,(packet,context)-> {
            Entity entity=context.player().getServerWorld().getEntityById(packet.intent().robotId());
            RobotDrive drive=get(entity);
            if(drive!=null)drive.receivePose(context.player(),packet);
        });
        ServerPlayNetworking.registerGlobalReceiver(DriveGoalPayload.ID,(packet,context)-> {
            Entity entity=context.player().getServerWorld().getEntityById(packet.intent().robotId());
            RobotDrive drive=get(entity);
            if(drive!=null)drive.receiveGoal(context.player(),packet);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,server)-> {
            if(handler.player.getVehicle() instanceof ControllableRobot robot) robot.releaseControl("Driver disconnected");
        });
    }
    /** Seat {@code player} in {@code entity} and claim it; false unless the entity is a free, nearby {@link ControllableRobot}. */
    public static boolean acquire(Entity entity,ServerPlayerEntity player) {
        if(!(entity instanceof ControllableRobot robot)) return false;
        if(dev.mujobots.drone.DroneControl.isPiloting(player)||dev.mujobots.remote.RobotRemote.isControlling(player)){
            reject(player,"message.minepilot.operator_busy");return false;
        }
        if(!dev.mujobots.MujoBots.packAvailable(entity)){reject(player,"message.minepilot.drive_pack");return false;}
        RobotDrive previous=get(entity);
        if(previous!=null) {
            if(!previous.owns(player)){reject(player,"message.minepilot.drive_busy");return false;}
            previous.endTask("cancelled");previous.mode=Mode.MANUAL;previous.keys=0;previous.target=null;previous.ballId=null;previous.targetHeading=null;previous.feedback="";
            previous.lastInputTick=entity.getWorld().getTime();
            previous.publish(robot.observation());return true;
        }
        if(player.isSpectator()) {reject(player,"message.minepilot.drive_spectator");return false;}
        if(player.getWorld()!=entity.getWorld()||player.squaredDistanceTo(entity)>36||player.hasVehicle()&&player.getVehicle()!=entity
            || entity.hasPassengers()&&!entity.hasPassenger(player)) {reject(player,"message.minepilot.drive_distance");return false;}
        if(robot.controlSource()!=null) {
            if(robot.controlSource() instanceof InterruptibleRobotControlSource) robot.releaseControl("Player takeover");
            else {reject(player,"message.minepilot.drive_controller");return false;}
        }
        // Vanilla may restore RootVehicle from a previous session; do not treat
        // that persisted passenger relationship as an authority lease.
        if(player.getVehicle()==entity) player.stopRiding();
        RobotDrive source=new RobotDrive(entity,player);
        if(!robot.claimControl(source)) {reject(player,"message.minepilot.drive_failed");return false;}
        if(!player.startRiding(entity,false)) {robot.releaseControl("Unable to enter robot");reject(player,"message.minepilot.drive_failed");return false;}
        source.publish(robot.observation());
        return true;
    }
    public boolean owns(ServerPlayerEntity player) {return !released&&owner==player&&player.getVehicle()==body;}
    @Override public boolean permitsPassenger(Entity passenger) {return passenger==owner&&!released;}
    @Override public void passengerRemoved(Entity passenger) {if(passenger==owner) robot.releaseControl("Driver left");}
    public void receive(ServerPlayerEntity player,DrivePayload packet) {
        receive(player,packet,null,true);
    }
    public void receivePose(ServerPlayerEntity player,DrivePosePayload packet) {
        if(packet.intent().action()!=DrivePayload.CHASE)return;
        receive(player,packet.intent(),packet.heading(),true);
    }
    public void receiveGoal(ServerPlayerEntity player,DriveGoalPayload packet) {
        if(packet.intent().action()!=DrivePayload.CHASE)return;
        receive(player,packet.intent(),packet.hasHeading()?packet.heading():null,packet.precise());
    }
    private void receive(ServerPlayerEntity player,DrivePayload packet,Double heading,boolean precise) {
        if(!owns(player)) {reject(player,"message.minepilot.drive_busy");return;}
        if(packet.session()!=session||packet.sequence()<=requestedSequence) return;
        if(packet.action()<DrivePayload.KEEP||packet.action()>DrivePayload.RECOVER||(packet.keys()&~63)!=0
            ||!Double.isFinite(packet.headYaw())||!Double.isFinite(packet.headPitch())) return;
        requestedSequence=packet.sequence();lastInputTick=body.getWorld().getTime();
        // Look yaw also steers the body, so a headless robot keeps a look envelope of its own.
        var cap=robot.capabilities();keys=packet.keys();
        headYaw=headAvailable(cap)?DriveMath.clamp(packet.headYaw(),cap.minimumHeadYaw(),cap.maximumHeadYaw()):DriveMath.clamp(packet.headYaw(),-LOOK_YAW,LOOK_YAW);
        headPitch=headAvailable(cap)?DriveMath.clamp(packet.headPitch(),cap.minimumHeadPitch(),cap.maximumHeadPitch()):DriveMath.clamp(packet.headPitch(),LOOK_PITCH_UP,LOOK_PITCH_DOWN);
        if(packet.action()!=DrivePayload.KEEP) {
            feedback="";actionSequence=packet.sequence();action=packet.action();actionResult="accepted";
        }
        var recovery=robot.observation().recovery();
        if(recovery.ownsBody()||recovery.state()!=RobotRecoveryStatus.State.READY){
            keys=0;
            if(packet.action()==DrivePayload.MANUAL||packet.action()==DrivePayload.CHASE||packet.action()==DrivePayload.SHOOT){
                watch("Body protected by recovery state","interrupted");actionResult="body_protected";
                publish(robot.observation());return;
            }
        }
        switch(packet.action()) {
            case DrivePayload.MANUAL -> {endTask("cancelled");mode=Mode.MANUAL;target=null;ballId=null;targetHeading=null;}
            case DrivePayload.WATCH -> watch("Control released");
            case DrivePayload.LEAVE -> {robot.releaseControl("Driver left");return;}
            case DrivePayload.RECOVER -> {
                if(robot.requestRecovery()){watch("GET_UP requested","interrupted");}
                else {
                    actionResult=!cap.recovery()?"recovery_unsupported":recovery.ownsBody()?"recovery_busy":
                        recovery.state()==RobotRecoveryStatus.State.READY?"recovery_not_fallen":"recovery_unavailable";
                    feedback="GET_UP unavailable: robot is upright or already recovering";
                }
            }
            case DrivePayload.CHASE -> {
                Vec3d point=new Vec3d(packet.targetX(),packet.targetY(),packet.targetZ());
                if(!cap.walking()||heading!=null&&(!Double.isFinite(heading)||cap.maximumYawRate()<=0)){
                    actionResult="pose_unavailable";feedback="Requested movement or heading is unavailable";break;
                }
                if(!validPoint(point)||!Double.isFinite(packet.speed())) {
                    actionResult="invalid_target";feedback="Target needs loaded ground at the robot floor height within 48 blocks";break;
                }
                beginTask(packet.sequence(),heading==null?"chase":"pose");
                preciseArrival=precise;
                target=point;targetHeading=heading==null?null:DriveMath.wrap(heading);arrival=new DriveArrival(precise);
                speed=DriveMath.clamp(packet.speed(),.15,3);ballId=null;mode=Mode.CHASE;
            }
            case DrivePayload.SHOOT -> {
                if(!cap.shooting()||!(player.getServerWorld().getEntityById(packet.ballId()) instanceof FootballBallEntity ball)
                    ||ball.isRemoved()||ball.squaredDistanceTo(body)>48*48||!Double.isFinite(packet.speed())
                    ||!Double.isFinite(packet.targetX())||!Double.isFinite(packet.targetY())||!Double.isFinite(packet.targetZ())
                    ||!validPoint(new Vec3d(packet.targetX(),packet.targetY(),packet.targetZ()))) {
                    actionResult=cap.shooting()?"invalid_shot":"shoot_unavailable";
                    feedback=cap.shooting()?"Select an available football and loaded ground endpoint within 48 blocks":"SHOOT unavailable on this robot";break;}
                if(Math.hypot(packet.targetX()-ball.getX(),packet.targetZ()-ball.getZ())<.2){
                    actionResult="invalid_shot";feedback="Shot direction is too short";break;
                }
                beginTask(packet.sequence(),"shoot");targetHeading=null;
                ballId=ball.getUuid();target=new Vec3d(packet.targetX(),packet.targetY(),packet.targetZ());
                shotHeading=Math.atan2(-(target.z-ball.getZ()),target.x-ball.getX());
                speed=DriveMath.clamp(packet.speed(),cap.minimumShotSpeed(),cap.maximumShotSpeed());mode=Mode.SHOOT;
            }
            default -> { }
        }
        publish(robot.observation());
    }
    private boolean validPoint(Vec3d point) {
        return GroundTarget.valid(body,point);
    }
    @Override public void beforeStep(RobotControlContext context) {
        if(!owns(owner)||!owner.isAlive()||owner.isDisconnected()||owner.getWorld()!=body.getWorld()) {robot.releaseControl("Driver unavailable");return;}
        if(body.getWorld().getTime()-lastInputTick>10) watch("Input paused","unknown");
        RobotObservation state=context.observation();
        observeMotion(state);
        if(state.recovery().ownsBody()||state.recovery().state()!=RobotRecoveryStatus.State.READY)
            watch("Body protected by recovery state","interrupted");
        switch(mode) {
            case MANUAL -> command=DriveMath.manual(keys,headYaw);
            case CHASE -> {
                Vec3d delta=target.subtract(state.rootPosition());
                var step=arrival.update(delta.x,delta.z,state.yaw(),state.localVx(),state.localVy(),state.yawRate(),
                    state.nativeTime(),speed,targetHeading);
                command=step.command();targetDistance=step.distance();headingError=step.headingError();
                taskPhase=step.phase();stableSeconds=step.stableSeconds();stalled=step.stalled();
                if(step.completed()){
                    resultSequence=taskSequence;
                    resultDistance=step.distance();resultHeadingError=step.headingError();
                    resultSpeed=Math.hypot(state.localVx(),state.localVy());resultYawRate=state.yawRate();
                    resultStableSeconds=step.stableSeconds();resultNativeTime=state.nativeTime();
                    endTask(preciseArrival?"completed":"reached");mode=Mode.WATCH;keys=0;
                    feedback=preciseArrival?"Target settled":"Target reached; physical motion may be settling";
                }else if(step.expired())watch("Target result unconfirmed","unknown");
            }
            case SHOOT -> {
                BallObservation ball=context.ball(ballId);
                if(ball==null) {watch("Ball unavailable","unknown");break;}
                Vec3d delta=ball.position().subtract(state.rootPosition());ballDistance=Math.hypot(delta.x,delta.z);targetDistance=ballDistance;
                context.shoot(ballId,shotHeading,speed);if(headAvailable(robot.capabilities()))context.head(headYaw,headPitch);
                command=new DriveMath.Command(0,0,0);return;
            }
            case WATCH -> command=new DriveMath.Command(0,0,0);
        }
        var cap=robot.capabilities();
        command=new DriveMath.Command(DriveMath.clamp(command.vx(),cap.minimumForward(),cap.maximumForward()),
            DriveMath.clamp(command.vy(),-cap.maximumLateral(),cap.maximumLateral()),DriveMath.clamp(command.yaw(),-cap.maximumYawRate(),cap.maximumYawRate()));
        context.walk(command.vx(),command.vy(),command.yaw());
        if(headAvailable(cap)&&!state.recovery().ownsBody()&&state.recovery().state()==RobotRecoveryStatus.State.READY)
            context.head(headYaw,headPitch);
    }
    @Override public void controlsApplied(long nativeStep) {
        appliedSequence=requestedSequence;
        if("accepted".equals(taskState)&&appliedSequence>=taskSequence)taskState="active";
    }
    @Override public void afterTick(RobotObservation observation) {publish(observation);}
    private void beginTask(long sequence,String kind){
        endTask("superseded");taskSequence=sequence;taskKind=kind;taskState="accepted";taskPhase="approaching";
        headingError=0;stableSeconds=0;stalled=false;
        resultDistance=0;resultHeadingError=0;resultSpeed=0;resultYawRate=0;resultStableSeconds=0;resultNativeTime=0;
        resultSequence=-1;
    }
    private void endTask(String result){
        if(!"active".equals(taskState)&&!"accepted".equals(taskState))return;
        terminalSequence=taskSequence;terminalResult=result;taskState=result;stalled=false;
    }
    private void watch(String reason) {watch(reason,"cancelled");}
    private void watch(String reason,String result) {
        endTask(result);mode=Mode.WATCH;keys=0;target=null;ballId=null;targetHeading=null;
        feedback=reason;command=new DriveMath.Command(0,0,0);
    }
    @Override public void released(String reason) {
        if(released) return;released=true;watch(reason);
        publish(robot.observation());
        if(owner.getVehicle()==body) owner.stopRiding();
    }
    private double feetY() {return body instanceof PhysicalRobot physical?body.getY()-physical.standingHeight():body.getY();}
    static boolean headAvailable(RobotCapabilities cap) {
        return cap.maximumHeadYaw()>cap.minimumHeadYaw()||cap.maximumHeadPitch()>cap.minimumHeadPitch();
    }
    private void observeMotion(RobotObservation observation){
        boolean quiet=Math.hypot(observation.localVx(),observation.localVy())<=DriveArrival.SPEED_TOLERANCE
            &&Math.abs(observation.yawRate())<=DriveArrival.YAW_RATE_TOLERANCE;
        if(!quiet)quietSince=Double.NaN;
        else if(Double.isNaN(quietSince)||observation.nativeTime()<quietSince)quietSince=observation.nativeTime();
        motionStableSeconds=Double.isNaN(quietSince)?0:Math.max(0,observation.nativeTime()-quietSince);
    }
    private void publish(RobotObservation observation) {
        observeMotion(observation);
        if(mode!=Mode.SHOOT) {
            ballDistance=-1;
            for(FootballBallEntity ball:((ServerWorld)body.getWorld()).getEntitiesByClass(FootballBallEntity.class,body.getBoundingBox().expand(48),e->!e.isRemoved())) {
                double distance=Math.hypot(ball.getX()-observation.rootPosition().x,ball.getZ()-observation.rootPosition().z);
                if(ballDistance<0 || distance<ballDistance) ballDistance=distance;
            }
        }
        NbtCompound out=new NbtCompound();out.putLong("session",released?0:session);out.putString("owner",released?"":owner.getUuidAsString());out.putString("mode",mode.name());
        out.putLong("requestedSequence",requestedSequence);out.putLong("appliedSequence",appliedSequence);out.putDouble("headYaw",headYaw);out.putDouble("headPitch",headPitch);
        out.putLong("actionSequence",actionSequence);out.putInt("action",action);out.putString("actionResult",actionResult);
        out.putInt("interactionVersion",3);out.putLong("taskSequence",taskSequence);out.putString("taskKind",taskKind);
        out.putBoolean("arrivalModesAvailable",true);out.putBoolean("preciseArrival",preciseArrival);
        out.putString("taskState",taskState);out.putString("taskPhase",taskPhase);
        out.putLong("terminalSequence",terminalSequence);out.putString("terminalResult",terminalResult);
        out.putDouble("headingError",headingError);out.putDouble("stableSeconds",stableSeconds);out.putBoolean("taskStalled",stalled);
        out.putDouble("actualYawRate",observation.yawRate());
        out.putDouble("nativeTime",observation.nativeTime());out.putDouble("motionStableSeconds",motionStableSeconds);
        out.putBoolean("motionSettled",motionStableSeconds>=DriveArrival.STABLE_SECONDS);
        out.putDouble("resultDistance",resultDistance);out.putDouble("resultHeadingError",resultHeadingError);
        out.putLong("resultSequence",resultSequence);
        out.putDouble("resultSpeed",resultSpeed);out.putDouble("resultYawRate",resultYawRate);
        out.putDouble("resultStableSeconds",resultStableSeconds);out.putDouble("resultNativeTime",resultNativeTime);
        out.putDouble("actualHeadYaw",observation.headYaw());out.putDouble("actualHeadPitch",observation.headPitch());
        out.putDouble("commandVx",command.vx());out.putDouble("commandVy",command.vy());out.putDouble("commandYaw",command.yaw());
        out.putDouble("actualVx",observation.localVx());out.putDouble("actualVy",observation.localVy());out.putDouble("bodyYaw",observation.yaw());
        out.putDouble("upright",observation.upright());out.putLong("physicsSteps",observation.physicsSteps());out.putLong("worldSubsteps",observation.worldSubsteps());out.putLong("worldNativeStep",observation.worldSubsteps());
        out.putDouble("shotHeading",shotHeading);out.putDouble("speed",speed);out.putDouble("targetDistance",targetDistance);out.putDouble("ballDistance",ballDistance);out.putString("feedback",feedback);
        out.putString("recoveryState",observation.recovery().state().name());
        out.putString("recoveryVariant",observation.recovery().variant());
        out.putLong("recoverySteps",observation.recovery().policySteps());
        out.putString("recoveryMessage",observation.recovery().message());
        // Capabilities let the HUD mark missing skills as unavailable without querying robot packages client-side.
        var cap=robot.capabilities();
        out.putBoolean("headAvailable",headAvailable(cap));out.putBoolean("shootAvailable",cap.shooting());
        out.putBoolean("poseAvailable",cap.walking()&&cap.maximumYawRate()>0);
        out.putBoolean("headAtLimit",headAvailable(cap)&&(Math.abs(observation.headYaw()-cap.minimumHeadYaw())<.035
            ||Math.abs(observation.headYaw()-cap.maximumHeadYaw())<.035));
        out.putBoolean("recoveryAvailable",cap.recovery());out.putBoolean("recoveryOwnsBody",observation.recovery().ownsBody());
        out.putDouble("maximumForward",cap.maximumForward());out.putDouble("minimumForward",cap.minimumForward());
        out.putDouble("maximumLateral",cap.maximumLateral());out.putDouble("maximumYawRate",cap.maximumYawRate());
        if(target!=null) {out.putDouble("targetX",target.x);out.putDouble("targetY",target.y);out.putDouble("targetZ",target.z);}
        if(targetHeading!=null)out.putDouble("targetHeading",targetHeading);
        if(ballId!=null)out.putUuid("ballUuid",ballId);
        status=out.copy();
        if(!owner.isDisconnected()&&ServerPlayNetworking.canSend(owner,DriveStatusPayload.ID)) ServerPlayNetworking.send(owner,new DriveStatusPayload(body.getId(),out));
    }
    private static void reject(ServerPlayerEntity player,String message) {player.sendMessage(Text.translatable(message),true);}
}
