package dev.minearena.football;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.minearena.MineArena;
import dev.minearena.arena.ArenaLayout;
import dev.mujobots.api.RobotControlContext;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/** Single physical robot, repeated foot contacts over >=3 m, then a separate contact-driven shot. */
public final class DribbleApproach implements FootballApproach {
    public enum State { SETTLE_START, DRIBBLE, ALIGN_SHOT, SETTLE_SHOT, SHOOT, FOLLOW_BALL, GOAL, FAILED, CANCELLED }
    enum RecoveryStage { CLEAR_SIDE, MOVE_BEHIND, APPROACH }
    private static final ChunkTicketType<UUID> TICKET = ChunkTicketType.create("minearena_dribble_football",Comparator.<UUID>naturalOrder());
    public static final double DT = .002, DEADLINE_SECONDS = 90;
    private static final int MAX_TRACE_SAMPLES = (int)(DEADLINE_SECONDS*50)+1;

    /** Runtime tuning changes only semantic commands/initial placement, never ball physics or acceptance distance. */
    public record Parameters(double initialBallX, double initialRobotGap, double initialRobotZ,
                             double dribbleSpeed, double dribbleFollowDistance, double dribbleLateral,
                             double controlDistance, double controlSpeed, double controlContactGap,
                             double shotBallX, double kickAimOffset,
                             double kickForward, double kickLateral, double kickTolerance,
                             double kickHeadingTolerance, double settleSeconds, double shotTargetSpeed, String dribbleReference, String dribbleSteering,
                             String dribbleController, String ampBundle, double ampTargetSpeed) {
        public Parameters {
            if(dribbleReference==null)dribbleReference=dribbleSpeed<=.2?"dribble":"walk";
            if(dribbleSteering==null)dribbleSteering="foot";
            if(dribbleController==null)dribbleController="reference";
            if(ampBundle==null)ampBundle="";
        }
        public static Parameters defaults() {
            return new Parameters(property("initialBallX",4),property("initialRobotGap",.55),property("initialRobotZ",-.10),
                property("dribbleSpeed",.19),property("dribbleFollowDistance",.42),property("dribbleLateral",-.08),
                // Preserve the measured contact-gap allowance when selecting
                // the shorter forward stride; same-foot contacts reached2.97s.
                property("controlDistance",.9),property("controlSpeed",1.5),property("controlContactGap",3.2),
                // Native stand-to-kick probe deflects the ball left by19.82deg.
                property("shotBallX",7.2),property("kickAimOffset",-.35),property("kickForward",.93),property("kickLateral",-.12),property("kickTolerance",.055),
                property("kickHeadingTolerance",.08),property("settleSeconds",.35),property("shotTargetSpeed",6),System.getProperty("minearena.dribble.dribbleReference","dribble"),System.getProperty("minearena.dribble.dribbleSteering","foot"),
                System.getProperty("minearena.dribble.dribbleController","reference"),System.getProperty("minearena.dribble.ampBundle",""),property("ampTargetSpeed",.4));
        }
        private static double property(String key,double fallback) {return Double.parseDouble(System.getProperty("minearena.dribble."+key,Double.toString(fallback)));}
        public boolean usesAmp(){return dribbleController.equals("amp");}
        public JsonObject json() {return com.google.gson.JsonParser.parseString(new com.google.gson.Gson().toJson(this)).getAsJsonObject();}
    }

    private final ArenaLayout layout;
    private final UUID ballId, runId;
    private final Parameters parameters;
    private DribbleEvidence dribble;
    private RobotEntity owner;
    private FootballTask source;
    private State state=State.SETTLE_START;
    private long steps, stateStarted, stableSteps, ballWaitSteps;
    private double lastNativeTime=-1, shootStarted=-1, shotImpulseBaseline, shotFootImpulse, firstShotContact=-1, shotWorldHeading;
    private Vec3d initialRobot, initialBall, previousRobot, previousBall;
    private double robotPath, maximumBallSpeed, minimumUpright=1, maximumFootForce;
    private boolean shotContact, written, ticketsHeld, dribbleRecovering, positioningSideways, dribbleTurning, shotHeadingKnown;
    private RecoveryStage dribbleRecoveryStage=RecoveryStage.APPROACH;
    private int dribbleClearanceSide;
    private String failure="", fileFailure="";
    private JsonArray trace=new JsonArray(), changes=new JsonArray();
    private JsonObject goalCrossing;

    DribbleApproach(BlockPos center,UUID ballId,UUID runId,Parameters parameters) {
        this.layout=new ArenaLayout(center); this.ballId=ballId; this.runId=runId; this.parameters=parameters;
        dribble=new DribbleEvidence(parameters.controlDistance,parameters.controlSpeed,parameters.controlContactGap);
    }
    public void attach(RobotEntity robot,FootballTask source) {
        this.source=source;
        owner=robot;
        if(robot.getWorld() instanceof ServerWorld world)acquireTickets(world);
        // Earlier task saves kept the in-progress absolute heading only in the controller.
        if(shootStarted>=0&&!shotHeadingKnown){shotWorldHeading=robot.dribble().worldHeading();shotHeadingKnown=true;}
        if(!finished()&&robot.controlSource()==null) {
            NbtCompound resumedKick=state==State.SHOOT&&robot.ballSkillActive()?robot.controllerState():null;
            if(robot.claimControl(source)&&resumedKick!=null)robot.controller().handoff().restoreLocomotion(resumedKick);
        }
    }
    public BlockPos center() {return layout.center();}
    public UUID ballId() {return ballId;}
    public State state() {return state;}
    public double elapsed() {return steps*DT;}
    public boolean goal() {return state==State.GOAL;}
    public boolean finished() {return state==State.GOAL||state==State.FAILED||state==State.CANCELLED;}
    public boolean dribbleQualified() {return dribble.qualified();}
    public void cancel() {if(!finished())finish(State.CANCELLED,"");}
    @Override public void released(String reason) {
        if(owner!=null&&!finished()&&!reason.toLowerCase(java.util.Locale.ROOT).contains("unload"))cancel();
    }

    @Override public void beforeStep(RobotControlContext context) {
        if(owner==null||finished()||!(owner.getWorld() instanceof ServerWorld world))return;
        owner.dribble().forwardReference(state==State.DRIBBLE&&!parameters.usesAmp()?parameters.dribbleReference:"walk");
        acquireTickets(world);
        var observation=context.observation();
        if(!(world.getEntity(ballId) instanceof FootballBallEntity ball)) {
            context.walk(0,0,0); steps++; ballWaitSteps++;
            if(ballWaitSteps>=1000)finish(State.FAILED,"BALL_MISSING_AFTER_CHUNK_LOAD");
            return;
        }
        ballWaitSteps=0;
        var observedBall=context.ball(ballId);
        if(observedBall==null){context.walk(0,0,0);return;}
        ball.observeFeet(owner);
        double time=observation.nativeTime();
        if(lastNativeTime>=0&&time+1e-9<lastNativeTime){finish(State.FAILED,"NATIVE_TIME_RESET");return;}
        Vec3d robot=observation.rootPosition(),position=observedBall.position();
        double yaw=observation.yaw(),speed=Math.hypot(observedBall.velocity().x,observedBall.velocity().z);
        if(!Double.isFinite(robot.x+robot.y+robot.z+position.x+position.y+position.z+speed+observation.upright())) {
            finish(State.FAILED,"NONFINITE_PHYSICS_STATE");return;
        }
        if(initialRobot==null){initialRobot=robot;initialBall=position;recordChange();}
        if(previousRobot!=null)robotPath+=horizontal(previousRobot,robot);
        minimumUpright=Math.min(minimumUpright,observation.upright());
        maximumBallSpeed=Math.max(maximumBallSpeed,speed);maximumFootForce=Math.max(maximumFootForce,ball.maximumFootForce());
        if(state==State.DRIBBLE)dribble.sample(time,position.x,horizontal(robot,position),speed,ball.lastFootContactSolveTime());
        if(shootStarted>=0) {
            shotFootImpulse=Math.max(0,ball.footImpulse()-shotImpulseBaseline);
            if(!shotContact&&shotFootImpulse>.02&&ball.lastFootContactSolveTime()+1e-9>=shootStarted) {
                shotContact=true;firstShotContact=ball.lastFootContactSolveTime();
            }
        }
        if(previousBall!=null) {
            var crossed=GoalDetector.crossing(previousBall,position,layout.opponentGoalLineX(),ArenaLayout.LINE_WIDTH,
                layout.centerTop().z,layout.centerTop().y,ArenaLayout.GOAL_WIDTH,ArenaLayout.GOAL_HEIGHT,FootballBallEntity.RADIUS);
            if(crossed!=null) {
                if(!dribble.qualified()||!shotContact){finish(State.FAILED,"GOAL_WITHOUT_DRIBBLE_AND_SHOT_EVIDENCE");return;}
                goalCrossing=point(crossed.center());goalCrossing.addProperty("fraction",crossed.fraction());
                goalCrossing.addProperty("nativeTime",lastNativeTime+(time-lastNativeTime)*crossed.fraction());
                goalCrossing.addProperty("wholeBallClearedPlaneX",crossed.clearedPlaneX());
                recordSample(time,robot,position,yaw,observation.upright(),speed,ball);finish(State.GOAL,"");return;
            }
        }
        if(observation.upright()<.55||robot.y<layout.centerTop().y+.35){finish(State.FAILED,"ROBOT_FELL");return;}
        if(elapsed()>DEADLINE_SECONDS){finish(State.FAILED,"TIMEOUT");return;}
        double bx=position.x-layout.centerTop().x,bz=position.z-layout.centerTop().z;
        if(Math.abs(bz)>ArenaLayout.WIDTH/2+FootballBallEntity.RADIUS||bx< -ArenaLayout.LENGTH/2-.6||bx>ArenaLayout.LENGTH/2+.601) {
            finish(State.FAILED,"BALL_OUT_WITHOUT_GOAL");return;
        }
        double dx=position.x-robot.x,dz=position.z-robot.z;
        double localX=Math.cos(yaw)*dx-Math.sin(yaw)*dz,localY=-Math.sin(yaw)*dx-Math.cos(yaw)*dz;
        double goalHeading=Math.atan2(-(layout.opponentGoal().z-position.z),layout.opponentGoal().x-position.x);
        double aimHeading=goalHeading+parameters.kickAimOffset;
        double headingError=wrap(aimHeading-yaw);
        double shotX=Math.cos(aimHeading)*dx-Math.sin(aimHeading)*dz;
        double shotY=-Math.sin(aimHeading)*dx-Math.cos(aimHeading)*dz;
        switch(state) {
            case SETTLE_START -> {
                if(parameters.usesAmp())owner.dribble().request(observedBall,new Vec3d(Math.cos(goalHeading),0,-Math.sin(goalHeading)),0,layout.centerTop().y);
                else context.walk(0,0,0);
                if(stateSeconds()>=1)change(State.DRIBBLE);
            }
            case DRIBBLE -> {
                if(dribble.qualified()&&bx>=parameters.shotBallX){context.walk(0,0,0);change(State.ALIGN_SHOT);}
                else if(parameters.usesAmp()) {
                    owner.dribble().request(observedBall,new Vec3d(Math.cos(goalHeading),0,-Math.sin(goalHeading)),parameters.ampTargetSpeed,layout.centerTop().y);
                } else {
                    double phase=owner.dribble().phase(parameters.dribbleReference);
                    boolean recentContact=ball.lastFootContactSolveTime()>=0&&time-ball.lastFootContactSolveTime()<=parameters.controlContactGap;
                    DribbleSteering steering=dribbleCommand(robot,position,yaw,goalHeading,parameters,dribbleRecovering,positioningSideways,phase,dribbleRecoveryStage,dribbleClearanceSide,dribbleTurning,recentContact);
                    if(steering.recovering&&!dribbleRecovering)owner.dribble().clearForwardPhase();
                    dribbleRecovering=steering.recovering;
                    positioningSideways=steering.sideways;
                    dribbleRecoveryStage=steering.stage;
                    dribbleClearanceSide=steering.clearanceSide;
                    dribbleTurning=steering.turning;
                    context.walk(steering.command[0],steering.command[1],steering.command[2]);
                }
            }
            case ALIGN_SHOT -> {
                if(aligned(shotX,shotY,headingError,1)) {context.walk(0,0,0);change(State.SETTLE_SHOT);}
                else {
                    Vec3d staging=stagingPoint(position,aimHeading,parameters.kickForward,parameters.kickLateral);
                    PoseSteering steering=poseCommand(robot,staging,yaw,aimHeading,.20,parameters.kickTolerance*.7,positioningSideways);
                    positioningSideways=steering.sideways;
                    double[] command=steering.command;
                    context.walk(command[0],command[1],command[2]);
                }
            }
            case SETTLE_SHOT -> {
                context.walk(0,0,0);
                if(aligned(shotX,shotY,headingError,1.4)&&Math.hypot(observation.localVx(),observation.localVy())<.16
                    &&Math.abs(observation.yawRate())<.25&&speed<.25)stableSteps++;else stableSteps=0;
                if(stableSteps*DT>=parameters.settleSeconds) {
                    shootStarted=time;shotWorldHeading=aimHeading;shotHeadingKnown=true;shotImpulseBaseline=ball.footImpulse();change(State.SHOOT);
                    context.shoot(ballId,shotWorldHeading,parameters.shotTargetSpeed);
                } else if(stateSeconds()>2.5)change(State.ALIGN_SHOT);
            }
            case SHOOT -> {
                context.shoot(ballId,shotWorldHeading,parameters.shotTargetSpeed);
                if(shotContact&&position.x-robot.x>1.0){context.walk(0,0,0);change(State.FOLLOW_BALL);}
                else if(stateSeconds()>5&&!shotContact)finish(State.FAILED,"SHOOT_WITHOUT_FOOT_CONTACT");
            }
            case FOLLOW_BALL -> context.walk(0,0,0);
            default -> { }
        }
        if(steps%10==0)recordSample(time,robot,position,yaw,observation.upright(),speed,ball);
        previousRobot=robot;previousBall=position;lastNativeTime=time;steps++;
    }

    private boolean aligned(double x,double y,double heading,double scale) {
        return Math.abs(x-parameters.kickForward)<=parameters.kickTolerance*scale
            &&Math.abs(y-parameters.kickLateral)<=parameters.kickTolerance*scale
            &&Math.abs(heading)<=parameters.kickHeadingTolerance*scale;
    }
    record DribbleSteering(double[] command,boolean recovering,boolean sideways,RecoveryStage stage,int clearanceSide,boolean turning) {}
    record PoseSteering(double[] command,boolean sideways) {}
    /** Direction references keep body heading while recovering the ball's foot-contact placement. */
    static DribbleSteering dribbleCommand(Vec3d robot,Vec3d ball,double yaw,double goalHeading,Parameters p,boolean recovering,boolean sideways,double phase) {
        return dribbleCommand(robot,ball,yaw,goalHeading,p,recovering,sideways,phase,RecoveryStage.APPROACH,0);
    }
    static DribbleSteering dribbleCommand(Vec3d robot,Vec3d ball,double yaw,double goalHeading,Parameters p,boolean recovering,boolean sideways,double phase,RecoveryStage stage,int clearanceSide) {
        return dribbleCommand(robot,ball,yaw,goalHeading,p,recovering,sideways,phase,stage,clearanceSide,false);
    }
    static DribbleSteering dribbleCommand(Vec3d robot,Vec3d ball,double yaw,double goalHeading,Parameters p,boolean recovering,boolean sideways,double phase,RecoveryStage stage,int clearanceSide,boolean turning) {
        return dribbleCommand(robot,ball,yaw,goalHeading,p,recovering,sideways,phase,stage,clearanceSide,turning,true);
    }
    static DribbleSteering dribbleCommand(Vec3d robot,Vec3d ball,double yaw,double goalHeading,Parameters p,boolean recovering,boolean sideways,double phase,RecoveryStage stage,int clearanceSide,boolean turning,boolean recentContact) {
        double dx=ball.x-robot.x,dz=ball.z-robot.z;
        double localX=Math.cos(yaw)*dx-Math.sin(yaw)*dz;
        double localY=-Math.sin(yaw)*dx-Math.cos(yaw)*dz;
        double headingError=wrap(goalHeading-yaw);
        double goalX=Math.cos(goalHeading)*dx-Math.sin(goalHeading)*dz;
        double goalY=-Math.sin(goalHeading)*dx-Math.cos(goalHeading)*dz;
        double desiredHeading=p.dribbleSteering.equals("goal")?goalHeading:
            Math.atan2(-dz,dx)-Math.asin(clamp(p.dribbleLateral/Math.hypot(dx,dz),-.75,.75));
        if(localX<.05||Math.abs(localY-p.dribbleLateral)>.28||Math.abs(wrap(desiredHeading-goalHeading))>Math.PI/2)recovering=true;
        if(recovering) {
            // Stay in recovery until the actual placement is reached. Rotating
            // the body must not flip the mode while still in front of the ball.
            if(Math.abs(goalX-p.dribbleFollowDistance)<.10&&Math.abs(goalY-p.dribbleLateral)<.08&&Math.abs(headingError)<.15)recovering=false;
            else {
                // Choose the outside route once. Retraction while a ball is
                // among the feet drags it backwards, so first clear its side.
                if(clearanceSide==0) {
                    clearanceSide=goalY>0?-1:goalY<0?1:p.dribbleLateral<0?1:-1;
                    stage=goalX<.25?(Math.abs(goalY)<.35?RecoveryStage.CLEAR_SIDE:RecoveryStage.MOVE_BEHIND):RecoveryStage.APPROACH;
                } else if(stage==RecoveryStage.APPROACH&&goalX<.25) {
                    stage=Math.abs(goalY)<.35?RecoveryStage.CLEAR_SIDE:RecoveryStage.MOVE_BEHIND;
                }
                if(stage==RecoveryStage.CLEAR_SIDE) {
                    if(-clearanceSide*goalY<.45)
                        return new DribbleSteering(goalCommand(0,clearanceSide*.18,yaw,goalHeading),true,true,stage,clearanceSide,false);
                    stage=RecoveryStage.MOVE_BEHIND;
                    sideways=false;
                }
                // Lateral realignment must happen behind the ball. Once that
                // is complete, allow the forward gap to close to the foot lane.
                boolean lateralCorrection=sideways?Math.abs(goalY-p.dribbleLateral)>.04:Math.abs(goalY-p.dribbleLateral)>.08;
                if(stage==RecoveryStage.APPROACH&&lateralCorrection&&goalX<.55)stage=RecoveryStage.MOVE_BEHIND;
                if(stage==RecoveryStage.MOVE_BEHIND) {
                    if(goalX<.60)
                        return new DribbleSteering(goalCommand(-.18,0,yaw,goalHeading),true,false,stage,clearanceSide,false);
                    stage=RecoveryStage.APPROACH;
                    sideways=false;
                }
                PoseSteering steering=poseCommand(robot,stagingPoint(ball,goalHeading,p.dribbleFollowDistance,p.dribbleLateral),yaw,goalHeading,.22,.08,sideways);
                return new DribbleSteering(steering.command,true,steering.sideways,stage,clearanceSide,false);
            }
        }
        double turn=clamp(2*wrap(desiredHeading-yaw),-.5,.5);
        double footHeadingError=Math.abs(wrap(desiredHeading-yaw));
        turning=turning?footHeadingError>.2:footHeadingError>.6;
        double minimumForward=Math.min(.25,p.dribbleSpeed);
        double forward=clamp(p.dribbleSpeed+(localX-p.dribbleFollowDistance)*.8,minimumForward,p.dribbleSpeed);
        // The selected forward stride's toe swing is at phase.205-.432.
        // attempt03's hard kicks occurred there with the ball inside.30m;
        // slow only this contact window, preserving the rest of the stride.
        if(phase>=.205&&phase<=.432&&localX<.30)forward=Math.min(forward,.18);
        else if(localX>.35&&recentContact)forward=p.dribbleSpeed*1.5;
        if(turning)forward=0;
        else forward*=Math.pow(Math.cos(footHeadingError),2);
        return new DribbleSteering(new double[]{forward,0,turn},false,false,RecoveryStage.APPROACH,0,turning);
    }
    /** Commands the actual backward/side-step references, preserving the desired body heading. */
    static PoseSteering poseCommand(Vec3d from,Vec3d target,double yaw,double finalHeading,double maximumSpeed,double tolerance,boolean sideways) {
        double dx=target.x-from.x,dz=target.z-from.z;
        // Select the correction axis in the fixed target heading. Instantaneous
        // body yaw sway must not turn a longitudinal error into a side-step.
        double x=Math.cos(finalHeading)*dx-Math.sin(finalHeading)*dz,y=-Math.sin(finalHeading)*dx-Math.cos(finalHeading)*dz;
        double forward=Math.abs(x)<=tolerance?0:clamp(x*.9,-maximumSpeed,maximumSpeed);
        double side=Math.abs(y)<=tolerance?0:clamp(y*.9,-maximumSpeed,maximumSpeed);
        // The package supplies cardinal gaits. Finish one lateral correction
        // before advancing, rather than restarting a different gait at50Hz.
        if(sideways&&Math.abs(y)<=tolerance*.5)sideways=false;
        else if(!sideways&&Math.abs(y)>tolerance)sideways=true;
        if(sideways){forward=0;side=clamp(y*.9,-maximumSpeed,maximumSpeed);}
        else side=0;
        return new PoseSteering(goalCommand(forward,side,yaw,finalHeading),sideways);
    }
    private static double[] goalCommand(double forward,double side,double yaw,double finalHeading) {
        double error=wrap(finalHeading-yaw),turn=clamp(error*1.5,-.5,.5);
        if(Math.abs(error)>.2)return new double[]{0,0,turn};
        double bodyForward=Math.cos(error)*forward-Math.sin(error)*side;
        double bodySide=Math.sin(error)*forward+Math.cos(error)*side;
        // The runtime selects cardinal references; keep the dominant body
        // component after transforming the chosen goal-aligned correction.
        return Math.abs(bodyForward)>=Math.abs(bodySide)?new double[]{bodyForward,0,turn}:new double[]{0,bodySide,turn};
    }
    /** Inverse of the robot local-ball coordinates, expressed in Minecraft's X/Z ground plane. */
    static Vec3d stagingPoint(Vec3d ball,double heading,double forward,double lateral) {
        return new Vec3d(ball.x-Math.cos(heading)*forward+Math.sin(heading)*lateral,
            ball.y,ball.z+Math.sin(heading)*forward+Math.cos(heading)*lateral);
    }
    /** Forward-only navigation: rotate toward the staging point, advance, then face the goal. */
    static double[] walkTo(Vec3d from,Vec3d target,double yaw,double finalHeading,double maximumSpeed,double tolerance) {
        double distance=horizontal(from,target);
        double desired=distance>tolerance?Math.atan2(-(target.z-from.z),target.x-from.x):finalHeading;
        double error=wrap(desired-yaw),turn=clamp(error*1.5,-.4,.4);
        double forward=distance<=tolerance||Math.abs(error)>.35?0:Math.min(maximumSpeed,distance*.9);
        return new double[]{forward,0,turn};
    }
    private double stateSeconds(){return (steps-stateStarted)*DT;}
    private void change(State next){state=next;stateStarted=steps;stableSteps=0;recordChange();}
    private void recordChange(){JsonObject item=new JsonObject();item.addProperty("elapsedSeconds",elapsed());item.addProperty("state",state.name());changes.add(item);}
    private void finish(State terminal,String reason) {
        state=terminal;stateStarted=steps;failure=reason;recordChange();
        if(owner!=null){owner.dribble().forwardReference("walk");owner.walk(0,0,0);if(owner.controlSource()==source)owner.releaseControl("Football scenario finished");
            if(owner.getWorld() instanceof ServerWorld world)releaseTickets(world);}
        writeReceipt();
    }
    private void acquireTickets(ServerWorld world){if(!ticketsHeld&&!finished()){world.getChunkManager().addTicket(TICKET,new ChunkPos(center()),5,runId);ticketsHeld=true;}}
    public void releaseTickets(ServerWorld world){if(ticketsHeld){world.getChunkManager().removeTicket(TICKET,new ChunkPos(center()),5,runId);ticketsHeld=false;}}
    private void recordSample(double time,Vec3d robot,Vec3d ball,double yaw,double upright,double speed,FootballBallEntity contact) {
        if(trace.size()>=MAX_TRACE_SAMPLES)return;
        JsonObject sample=new JsonObject();sample.addProperty("nativeTime",time);sample.addProperty("elapsedSeconds",elapsed());sample.addProperty("state",state.name());
        sample.add("robotRoot",point(robot));sample.add("ball",point(ball));sample.addProperty("yaw",yaw);sample.addProperty("upright",upright);sample.addProperty("ballSpeed",speed);
        sample.addProperty("footImpulse",contact.footImpulse());sample.addProperty("lastFootContactSolveTime",contact.lastFootContactSolveTime());
        sample.addProperty("dribbleRecovering",dribbleRecovering);
        sample.addProperty("dribbleTurning",dribbleTurning);
        sample.addProperty("positioningSideways",positioningSideways);
        sample.addProperty("dribbleRecoveryStage",dribbleRecoveryStage.name());
        sample.addProperty("dribbleClearanceSide",dribbleClearanceSide);
        if(owner!=null){
            sample.addProperty("activeController",owner.dribble().active()?"AMP":"SONIC");
            sample.addProperty("ampPolicySteps",owner.dribble().inferences());
            sample.addProperty("reference",owner.dribble().active()?"amp_dribble":owner.dribble().currentReference());
            sample.addProperty("referenceFrame",owner.dribble().referenceFrame());
            double[] requested=owner.walkCommand();
            sample.addProperty("requestedVx",requested[0]);sample.addProperty("requestedVy",requested[1]);sample.addProperty("requestedYawRate",requested[2]);
        }
        sample.addProperty("controlledAdvanceMetres",dribble.bestQualifiedAdvance());sample.addProperty("contactEpisodes",dribble.contactEpisodes());trace.add(sample);
    }
    public JsonObject receipt() {
        JsonObject n=new JsonObject();n.addProperty("status",goal()?"passed":state==State.FAILED?"failed":state==State.CANCELLED?"cancelled":"running");
        n.addProperty("scenario","single-dribble-shoot");n.addProperty("supervisor","scene_coordinate_supervisor");if(owner!=null)n.addProperty("robotPackage",owner.robotId());
        n.addProperty("baseline",parameters.usesAmp()?"Configured ball controller and SONIC shooting on a fixed model; scene-state supervision":"Pack walking and ball skills; scene-state supervision");
        n.addProperty("runId",runId.toString());n.addProperty("ballUuid",ballId.toString());if(owner!=null)n.addProperty("robotUuid",owner.getUuidAsString());
        n.addProperty("state",state.name());n.addProperty("elapsedSeconds",elapsed());n.add("arenaCenter",point(layout.centerTop()));n.add("parameters",parameters.json());
        if(initialRobot!=null)n.add("initialRobotRoot",point(initialRobot));if(initialBall!=null)n.add("initialBallCenter",point(initialBall));
        n.addProperty("dribbleQualified",dribble.qualified());n.addProperty("requiredDribbleAdvanceMetres",DribbleEvidence.REQUIRED_ADVANCE);
        if(owner!=null)n.addProperty("ampPolicySteps",owner.dribble().inferences());
        n.addProperty("controlledDribbleAdvanceMetres",dribble.bestQualifiedAdvance());n.addProperty("bestNearbyAdvanceMetres",dribble.bestAdvance());
        n.addProperty("requiredDistinctContactEpisodes",DribbleEvidence.REQUIRED_CONTACT_EPISODES);n.addProperty("dribbleContactEpisodes",dribble.contactEpisodes());
        n.addProperty("bestSegmentContactEpisodes",dribble.bestSegmentEpisodes());n.addProperty("brokenDribbleSegments",dribble.brokenSegments());
        n.addProperty("maximumControlledContactGapSeconds",dribble.maximumObservedGap());n.addProperty("robotPathMetres",robotPath);
        n.addProperty("minimumUprightCosine",minimumUpright);n.addProperty("maximumBallSpeed",maximumBallSpeed);n.addProperty("maximumFootForce",maximumFootForce);
        n.addProperty("shootStartedNativeTime",shootStarted);n.addProperty("firstShotFootContactNativeTime",firstShotContact);n.addProperty("shotFootContactImpulse",shotFootImpulse);
        if(shootStarted>=0&&shotHeadingKnown)n.addProperty("shotWorldHeading",shotWorldHeading);
        n.addProperty("genuineFootContactAfterShoot",shotContact);if(goalCrossing!=null)n.add("goalCrossing",goalCrossing.deepCopy());
        n.addProperty("failureReason",failure);n.addProperty("traceSamples",trace.size());n.add("stateChanges",changes.deepCopy());n.addProperty("rawAttempt",path().toString());
        if(!fileFailure.isEmpty())n.addProperty("receiptWriteError",fileFailure);return n;
    }
    private Path path(){return FabricLoader.getInstance().getGameDir().resolve(".minearena/dribble-football/"+runId+"/attempt.json").toAbsolutePath().normalize();}
    private void writeReceipt(){if(written)return;try{Path p=path();Files.createDirectories(p.getParent());JsonObject full=receipt();full.add("trace50Hz",trace.deepCopy());Files.writeString(p,full.toString());written=true;}catch(IOException e){fileFailure=e.toString();MineArena.LOGGER.error("Cannot write football evidence",e);}}
    public NbtCompound save() {
        NbtCompound n=new NbtCompound();n.putLong("center",center().asLong());n.putUuid("ballId",ballId);n.putUuid("runId",runId);n.putString("parameters",parameters.json().toString());
        n.putString("state",state.name());n.putLong("steps",steps);n.putLong("stateStarted",stateStarted);n.putLong("stableSteps",stableSteps);n.putLong("ballWaitSteps",ballWaitSteps);
        n.putDouble("lastNativeTime",lastNativeTime);n.putDouble("shootStarted",shootStarted);if(shotHeadingKnown)n.putDouble("shotWorldHeading",shotWorldHeading);n.putDouble("shotImpulseBaseline",shotImpulseBaseline);n.putDouble("shotFootImpulse",shotFootImpulse);n.putDouble("firstShotContact",firstShotContact);
        put(n,"initialRobot",initialRobot);put(n,"initialBall",initialBall);put(n,"previousRobot",previousRobot);put(n,"previousBall",previousBall);
        n.putDouble("robotPath",robotPath);n.putDouble("maximumBallSpeed",maximumBallSpeed);n.putDouble("minimumUpright",minimumUpright);n.putDouble("maximumFootForce",maximumFootForce);
        n.putBoolean("shotContact",shotContact);n.putBoolean("written",written);n.putBoolean("dribbleRecovering",dribbleRecovering);n.putBoolean("positioningSideways",positioningSideways);n.putBoolean("dribbleTurning",dribbleTurning);n.putString("failure",failure);n.putString("fileFailure",fileFailure);n.put("dribble",dribble.save());
        n.putString("dribbleRecoveryStage",dribbleRecoveryStage.name());n.putInt("dribbleClearanceSide",dribbleClearanceSide);
        putEntries(n,"trace",trace);putEntries(n,"changes",changes);if(goalCrossing!=null)n.putString("goalCrossing",goalCrossing.toString());return n;
    }
    public static DribbleApproach restore(NbtCompound n) {
        Parameters p=new com.google.gson.Gson().fromJson(n.getString("parameters"),Parameters.class);
        DribbleApproach t=new DribbleApproach(BlockPos.fromLong(n.getLong("center")),n.getUuid("ballId"),n.getUuid("runId"),p);
        t.state=State.valueOf(n.getString("state"));t.steps=n.getLong("steps");t.stateStarted=n.getLong("stateStarted");t.stableSteps=n.getLong("stableSteps");t.ballWaitSteps=n.getLong("ballWaitSteps");
        t.lastNativeTime=n.getDouble("lastNativeTime");t.shootStarted=n.getDouble("shootStarted");t.shotHeadingKnown=n.contains("shotWorldHeading");t.shotWorldHeading=n.getDouble("shotWorldHeading");t.shotImpulseBaseline=n.getDouble("shotImpulseBaseline");t.shotFootImpulse=n.getDouble("shotFootImpulse");t.firstShotContact=n.getDouble("firstShotContact");
        t.initialRobot=get(n,"initialRobot");t.initialBall=get(n,"initialBall");t.previousRobot=get(n,"previousRobot");t.previousBall=get(n,"previousBall");
        t.robotPath=n.getDouble("robotPath");t.maximumBallSpeed=n.getDouble("maximumBallSpeed");t.minimumUpright=n.getDouble("minimumUpright");t.maximumFootForce=n.getDouble("maximumFootForce");
        t.shotContact=n.getBoolean("shotContact");t.written=n.getBoolean("written");t.dribbleRecovering=n.getBoolean("dribbleRecovering");t.positioningSideways=n.getBoolean("positioningSideways");t.dribbleTurning=n.getBoolean("dribbleTurning");t.failure=n.getString("failure");t.fileFailure=n.getString("fileFailure");t.dribble=DribbleEvidence.restore(n.getCompound("dribble"));
        t.dribbleRecoveryStage=n.contains("dribbleRecoveryStage")?RecoveryStage.valueOf(n.getString("dribbleRecoveryStage")):RecoveryStage.APPROACH;
        t.dribbleClearanceSide=n.getInt("dribbleClearanceSide");
        t.trace=entries(n,"trace");t.changes=entries(n,"changes");if(n.contains("goalCrossing"))t.goalCrossing=JsonParser.parseString(n.getString("goalCrossing")).getAsJsonObject();return t;
    }
    private static void put(NbtCompound n,String name,Vec3d p){if(p!=null){NbtCompound v=new NbtCompound();v.putDouble("x",p.x);v.putDouble("y",p.y);v.putDouble("z",p.z);n.put(name,v);}}
    private static Vec3d get(NbtCompound n,String name){if(!n.contains(name))return null;var v=n.getCompound(name);return new Vec3d(v.getDouble("x"),v.getDouble("y"),v.getDouble("z"));}
    private static JsonObject point(Vec3d p){JsonObject n=new JsonObject();n.addProperty("x",p.x);n.addProperty("y",p.y);n.addProperty("z",p.z);return n;}
    private static void putEntries(NbtCompound n,String name,JsonArray values){NbtList list=new NbtList();for(var value:values)list.add(NbtString.of(value.toString()));n.put(name,list);}
    private static JsonArray entries(NbtCompound n,String name){JsonArray values=new JsonArray();NbtList list=n.getList(name,NbtElement.STRING_TYPE);for(int i=0;i<list.size();i++)values.add(JsonParser.parseString(list.getString(i)));return values;}
    private static double horizontal(Vec3d a,Vec3d b){return Math.hypot(a.x-b.x,a.z-b.z);}
    private static double wrap(double a){return Math.atan2(Math.sin(a),Math.cos(a));}
    private static double clamp(double v,double min,double max){return Math.max(min,Math.min(max,v));}
}
