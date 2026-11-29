package dev.minearena.football;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujocraft.physics.Frames;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.api.RobotControlContext;
import dev.minearena.MineArena;
import dev.minearena.arena.ArenaLayout;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Comparator;

/**
 * Scene-coordinate task supervision; learned WALK/SHOOT and shared contacts produce all movement.
 * Supervises walking/ball-skill capabilities with the original corner staging geometry.
 */
public final class CornerApproach implements FootballApproach {
    private Entity owner;
    private FootballTask source;
    private RobotControlContext active;
    public void attach(dev.mujobots.entity.RobotEntity robot,FootballTask source){
        this.source=source;
        owner=robot;if(!finished() && robot.controlSource()==null)robot.claimControl(source);
        if(robot.getWorld() instanceof ServerWorld world)acquireTickets(world);
    }
    @Override public void released(String reason){if(owner!=null&&!finished()&&!reason.toLowerCase(java.util.Locale.ROOT).contains("unload"))cancel(owner);}
    public enum State { SETTLE_START, APPROACH, FINE_ALIGN, SETTLE_SHOT, SHOOT, FOLLOW_BALL, GOAL, FAILED, CANCELLED }
    private static final double DT = .002, DEADLINE_SECONDS = 90;
    private static final int MAX_TRACE_SAMPLES = (int)(DEADLINE_SECONDS * 50) + 1;
    private static final ChunkTicketType<UUID> TICKET = ChunkTicketType.create("minearena_football",Comparator.<UUID>naturalOrder());
    private static final int TICKET_RADIUS = 5;
    private final ArenaLayout layout;
    private final UUID ballId, runId;
    private State state = State.SETTLE_START;
    private long steps, stateStarted, stableSteps;
    private double firstNativeTime = -1, lastNativeTime = -1;
    private Vec3d initialRobot, initialBall, previousRobot, previousBall;
    private double robotPath, maximumBallSpeed, minimumUpright = 1;
    private double shootStarted = -1, shotImpulseBaseline, shotFootImpulse, firstShotContact = -1;
    private double maximumFootForce;
    private boolean shotContact, written;
    private boolean ticketsHeld, ballWasMissing;
    private int ballWaitSteps;
    private long totalBallWaitSteps;
    private String failure = "", fileFailure = "";
    private JsonArray trace = new JsonArray(), changes = new JsonArray();
    private JsonObject goalCrossing;

    CornerApproach(BlockPos center, UUID ballId, UUID runId) {
        this.layout = new ArenaLayout(center); this.ballId = ballId; this.runId = runId;
    }

    public BlockPos center() { return layout.center(); }
    public UUID ballId() { return ballId; }
    public State state() { return state; }
    public double elapsed() { return steps * DT; }
    public boolean goal() { return state == State.GOAL; }
    public boolean finished() { return state == State.GOAL || state == State.FAILED || state == State.CANCELLED; }

    @Override public void cancel() { if(owner!=null)cancel(owner); }
    public void cancel(Entity robot) {
        if (finished()) return;
        state = State.CANCELLED;
        stateStarted = steps;
        stop(robot);
        if(robot.getWorld() instanceof ServerWorld world) releaseTickets(world);
        recordChange();
        writeReceipt();
    }

    /** Semantic command supervision. Observations belong to the same native integration step. */
    @Override public void beforeStep(RobotControlContext context) {
        active=context;Entity robot=owner;
        if(!(robot instanceof PhysicalRobot body))return;
        var observation=context.observation();
        if (finished()) return;
        if (!(robot.getWorld() instanceof ServerWorld world)) return;
        acquireTickets(world);
        if (!(world.getEntity(ballId) instanceof FootballBallEntity ball)) {
            // Entity chunks can finish loading after their linked robot on world reopen.
            // Ticket ownership belongs to this mission, never to the user's forced-chunk set.
            if(!ballWasMissing) {
                ballWasMissing=true; body.stopMotion(); stableSteps=0; recordEvent("BALL_CHUNK_LOAD_WAIT");
            }
            active.walk(0,0,0);
            ballWaitSteps++; totalBallWaitSteps++; steps++;
            if(ballWaitSteps>=1000) fail(robot,"BALL_MISSING_AFTER_CHUNK_LOAD");
            return;
        }
        if(ballWasMissing) {
            ballWasMissing=false; ballWaitSteps=0; recordEvent("BALL_CHUNK_LOADED");
            // A SHOOT module left for the zero-WALK load wait re-enters normally;
            // physical states and ball position are never reset by this transition.
            // SHOOT resumes through the semantic command below.
        }
        double nativeTime = observation.nativeTime();
        if (lastNativeTime >= 0 && nativeTime + 1e-9 < lastNativeTime) { fail(robot,"NATIVE_TIME_RESET"); return; }
        var ballState=context.ball(ballId);
        if(ballState==null){context.walk(0,0,0);return;}
        ball.observeFeet(body);
        Vec3d robotPosition=observation.rootPosition(),ballPosition=ballState.position();
        double yaw=observation.yaw(),upright=observation.upright();
        double groundSpeed=Math.hypot(observation.localVx(),observation.localVy());
        double ballSpeed=ballState.velocity().length();
        maximumBallSpeed = Math.max(maximumBallSpeed,ballSpeed);
        minimumUpright = Math.min(minimumUpright,upright);
        maximumFootForce = Math.max(maximumFootForce,ball.maximumFootForce());
        if (initialRobot == null) {
            firstNativeTime = nativeTime;
            initialRobot = robotPosition.add(0,-body.standingHeight(),0);
            initialBall = ballPosition;
            if (horizontal(initialRobot,layout.corner()) > 1e-4 || initialBall.distanceTo(layout.ballCenter(FootballBallEntity.RADIUS)) > 1e-4) {
                fail(robot,"INITIAL_CONDITION_MISMATCH"); return;
            }
            recordChange();
        }
        if (previousRobot != null) robotPath += horizontal(previousRobot,robotPosition);
        if (shootStarted >= 0) {
            shotFootImpulse = Math.max(0,ball.footImpulse()-shotImpulseBaseline);
            if (!shotContact && shotFootImpulse > .02 && ball.lastFootContactSolveTime()+1e-9 >= shootStarted) {
                shotContact = true; firstShotContact = ball.lastFootContactSolveTime();
            }
        }
        if (previousBall != null) {
            GoalDetector.Crossing crossing = GoalDetector.crossing(previousBall,ballPosition,layout.opponentGoalLineX(),
                ArenaLayout.LINE_WIDTH,layout.centerTop().z,layout.centerTop().y,ArenaLayout.GOAL_WIDTH,ArenaLayout.GOAL_HEIGHT,FootballBallEntity.RADIUS);
            if (crossing != null && shotContact && shootStarted >= 0) {
                goalCrossing = point(crossing.center());
                goalCrossing.addProperty("nativeTime",lastNativeTime+(nativeTime-lastNativeTime)*crossing.fraction());
                goalCrossing.addProperty("fraction",crossing.fraction());
                goalCrossing.addProperty("wholeBallClearedPlaneX",crossing.clearedPlaneX());
                goalCrossing.addProperty("afterGenuineShootFootContact",true);
                state = State.GOAL; stateStarted = steps;
                stop(robot); releaseTickets(world); recordChange(); recordSample(robotPosition,ballPosition,yaw,upright,ballSpeed,ball);
                writeReceipt(); return;
            }
        }
        if (upright < .6 || robotPosition.y < layout.centerTop().y+.65) { fail(robot,"ROBOT_FELL"); return; }
        if (elapsed() > DEADLINE_SECONDS) { fail(robot,"TIMEOUT"); return; }
        double relativeBallX = ballPosition.x-layout.centerTop().x, relativeBallZ = ballPosition.z-layout.centerTop().z;
        if (Math.abs(relativeBallZ) > ArenaLayout.WIDTH/2+FootballBallEntity.RADIUS
            || relativeBallX < -ArenaLayout.LENGTH/2-ArenaLayout.LINE_WIDTH/2-FootballBallEntity.RADIUS
            || relativeBallX > ArenaLayout.LENGTH/2+ArenaLayout.LINE_WIDTH/2+FootballBallEntity.RADIUS+.001) {
            fail(robot,"BALL_OUT_WITHOUT_GOAL"); return;
        }
        double dx = ballPosition.x-robotPosition.x, dz = ballPosition.z-robotPosition.z;
        double localBallX = Math.cos(yaw)*dx-Math.sin(yaw)*dz;
        double localBallY = -Math.sin(yaw)*dx-Math.cos(yaw)*dz;
        switch (state) {
            case SETTLE_START -> {
                active.walk(0,0,0);
                if (stateSeconds() >= 1.5) change(State.APPROACH);
            }
            case APPROACH -> {
                Vec3d target = new Vec3d(ballPosition.x-1,layout.centerTop().y,ballPosition.z+.1);
                if (horizontal(robotPosition,target) < .4) change(State.FINE_ALIGN);
                else approach(robot,robotPosition,target,yaw);
            }
            case FINE_ALIGN -> {
                if (staged(localBallX,localBallY,yaw)) { active.walk(0,0,0); change(State.SETTLE_SHOT); }
                else fine(robot,robotPosition,ballPosition,yaw);
            }
            case SETTLE_SHOT -> {
                active.walk(0,0,0);
                if (aligned(localBallX,localBallY,yaw) && groundSpeed < .12 && Math.abs(observation.yawRate()) < .2) stableSteps++;
                else stableSteps = 0;
                // Use the measured readiness window rather than waiting until
                // zero-WALK drift has already carried the ball out of it.
                if (stableSteps*DT >= .4) {
                    shootStarted = nativeTime; shotImpulseBaseline = ball.footImpulse();
                    shootCommand(robot,ballPosition,yaw,localBallX,localBallY); change(State.SHOOT);
                } else if (stateSeconds() >= 2.5 && !aligned(localBallX,localBallY,yaw)) change(State.FINE_ALIGN);
            }
            case SHOOT -> {
                if (!((ControllableRobot)robot).capabilities().shooting()) {
                    // Without shooting capability, dribble the ball
                    // into the goal with WALK contacts only.
                    Vec3d toGoal=new Vec3d(layout.opponentGoal().x-ballPosition.x,0,layout.opponentGoal().z-ballPosition.z).normalize();
                    approach(robot,robotPosition,ballPosition.add(toGoal.multiply(.3)),yaw);
                    break;
                }
                shootCommand(robot,ballPosition,yaw,localBallX,localBallY);
                if (shotContact && horizontal(ballPosition,initialBall) > 1.3) {
                    body.stopMotion(); active.walk(0,0,0); change(State.FOLLOW_BALL);
                }
            }
            case FOLLOW_BALL -> active.walk(0,0,0);
            default -> { }
        }
        if (steps % 10 == 0) recordSample(robotPosition,ballPosition,yaw,upright,ballSpeed,ball);
        previousRobot = robotPosition; previousBall = ballPosition; lastNativeTime = nativeTime;
        steps++;
    }

    private void approach(Entity robot, Vec3d from, Vec3d to, double yaw) {
        double desired = Math.atan2(-(to.z-from.z),to.x-from.x), error = wrap(desired-yaw);
        double turn = command(error,1.5,.8,.18,.025);
        double forward = Math.abs(error) > .7 ? .18 : .6;
        double lateral = Math.abs(error) > .7 ? 0 : clamp(.5*Math.sin(error),-.25,.25);
        if (Math.abs(lateral) < .1) lateral = 0;
        active.walk(forward,lateral,turn);
    }
    private void fine(Entity robot, Vec3d from, Vec3d ball, double yaw) {
        double turn = command(wrap(-yaw),1.5,.5,.18,.025);
        double dx = ball.x-.4-from.x, dz = ball.z+.1-from.z;
        double localX = Math.cos(yaw)*dx-Math.sin(yaw)*dz;
        double localY = -Math.sin(yaw)*dx-Math.cos(yaw)*dz;
        if (Math.abs(wrap(yaw)) > .12) active.walk(0,0,turn);
        else active.walk(command(localX,1.5,.18,.12,.015),command(localY,1.5,.18,.12,.015),turn);
    }
    private void shootCommand(Entity robot,Vec3d ball,double yaw,double localBallX,double localBallY) {
        double heading=Math.atan2(-(layout.opponentGoal().z-ball.z),layout.opponentGoal().x-ball.x);
        active.shoot(ballId,heading,9);
    }
    private static boolean staged(double ballX,double ballY,double yaw) {
        return ballX >= .38 && ballX <= .42 && ballY >= .08 && ballY <= .12 && Math.abs(wrap(yaw)) < .04;
    }
    private static boolean aligned(double ballX,double ballY,double yaw) {
        return ballX >= .36 && ballX <= .44 && ballY >= .06 && ballY <= .14 && Math.abs(wrap(yaw)) < .05;
    }
    private double stateSeconds() { return (steps-stateStarted)*DT; }
    private void change(State next) { state=next; stateStarted=steps; stableSteps=0; recordChange(); }
    private void fail(Entity robot,String reason) {
        failure=reason; state=State.FAILED; stateStarted=steps; stop(robot);
        if(robot.getWorld() instanceof ServerWorld world) releaseTickets(world);
        recordChange(); writeReceipt();
    }
    private void stop(Entity robot) {
        if(robot instanceof PhysicalRobot body) body.stopMotion();
        if(robot instanceof ControllableRobot controllable && controllable.controlSource()==source) controllable.releaseControl("Scenario finished");
    }
    private void recordChange() {
        JsonObject change=new JsonObject(); change.addProperty("elapsedSeconds",elapsed()); change.addProperty("state",state.name()); changes.add(change);
    }
    private void recordEvent(String name) {
        JsonObject event=new JsonObject(); event.addProperty("elapsedSeconds",elapsed()); event.addProperty("state",state.name()); event.addProperty("event",name); changes.add(event);
    }
    private void acquireTickets(ServerWorld world) {
        if(ticketsHeld||finished()) return;
        world.getChunkManager().addTicket(TICKET,new ChunkPos(center()),TICKET_RADIUS,runId);
        ticketsHeld=true;
    }
    /** Runtime leases are released on completion, cancellation and owning entity unload. */
    public void releaseTickets(ServerWorld world) {
        if(!ticketsHeld) return;
        world.getChunkManager().removeTicket(TICKET,new ChunkPos(center()),TICKET_RADIUS,runId);
        ticketsHeld=false;
    }
    private void recordSample(Vec3d robot,Vec3d ball,double yaw,double upright,double speed,FootballBallEntity entity) {
        if(trace.size() >= MAX_TRACE_SAMPLES) return;
        JsonObject sample=new JsonObject(); sample.addProperty("elapsedSeconds",elapsed()); sample.addProperty("state",state.name());
        sample.add("robot",point(robot)); sample.addProperty("yaw",yaw); sample.addProperty("upright",upright);
        sample.add("ball",point(ball)); sample.addProperty("ballSpeed",speed); sample.addProperty("footImpulse",entity.footImpulse()); trace.add(sample);
    }
    public JsonObject receipt() {
        JsonObject out=new JsonObject(); out.addProperty("status",goal()?"passed":state==State.CANCELLED?"cancelled":state==State.FAILED?"failed":"running");
        out.addProperty("scenario","corner-center-opponent-goal"); out.addProperty("supervisor","scene_coordinate_supervisor");
        out.addProperty("runId",runId.toString()); out.addProperty("state",state.name()); out.addProperty("elapsedSeconds",elapsed());
        out.addProperty("ballUuid",ballId.toString()); out.add("arenaCenter",point(layout.centerTop()));
        if(initialRobot!=null) out.add("initialRobotFeet",point(initialRobot));
        if(initialBall!=null) out.add("initialBallCenter",point(initialBall));
        out.addProperty("robotPathMetres",robotPath); out.addProperty("minimumUprightCosine",minimumUpright);
        out.addProperty("maximumBallSpeed",maximumBallSpeed); out.addProperty("maximumFootForce",maximumFootForce);
        out.addProperty("shootStartedNativeTime",shootStarted); out.addProperty("firstShotFootContactNativeTime",firstShotContact);
        out.addProperty("shotFootContactImpulse",shotFootImpulse); out.addProperty("genuineFootContactAfterShoot",shotContact);
        if(goalCrossing!=null) out.add("goalCrossing",goalCrossing.deepCopy());
        out.addProperty("goalMouthWidth",ArenaLayout.GOAL_WIDTH); out.addProperty("goalMouthHeight",ArenaLayout.GOAL_HEIGHT);
        out.addProperty("actualLineWidth",ArenaLayout.LINE_WIDTH); out.addProperty("sourceLineWidth",ArenaLayout.SOURCE_LINE_WIDTH);
        out.addProperty("goalFloorContactTolerance",GoalDetector.FLOOR_CONTACT_TOLERANCE);
        out.addProperty("failureReason",failure); out.addProperty("rawAttempt",path().toString());
        out.addProperty("waitingForBallChunk",ballWasMissing); out.addProperty("ballChunkWaitSubsteps",totalBallWaitSteps);
        if(!fileFailure.isEmpty()) out.addProperty("receiptWriteError",fileFailure);
        out.add("stateChanges",changes.deepCopy()); out.addProperty("traceSamples",trace.size());
        return out;
    }
    private Path path() {return FabricLoader.getInstance().getGameDir().resolve(".minearena/football/"+runId+"/attempt.json").toAbsolutePath().normalize();}
    private void writeReceipt() {
        if(written) return;
        try {
            Path path=path(); Files.createDirectories(path.getParent());
            JsonObject full=receipt(); full.add("trace50Hz",trace.deepCopy());
            Files.writeString(path,full.toString()); written=true;
        }
        catch(IOException error) {fileFailure=error.toString(); MineArena.LOGGER.error("Could not write football attempt",error);}
    }

    public NbtCompound save() {
        NbtCompound out=new NbtCompound(); out.putLong("center",center().asLong()); out.putUuid("ballId",ballId); out.putUuid("runId",runId);
        out.putString("state",state.name()); out.putLong("steps",steps); out.putLong("stateStarted",stateStarted); out.putLong("stableSteps",stableSteps);
        out.putDouble("firstNativeTime",firstNativeTime); out.putDouble("lastNativeTime",lastNativeTime);
        put(out,"initialRobot",initialRobot); put(out,"initialBall",initialBall); put(out,"previousRobot",previousRobot); put(out,"previousBall",previousBall);
        out.putDouble("robotPath",robotPath); out.putDouble("maximumBallSpeed",maximumBallSpeed); out.putDouble("minimumUpright",minimumUpright);
        out.putDouble("shootStarted",shootStarted); out.putDouble("shotImpulseBaseline",shotImpulseBaseline); out.putDouble("shotFootImpulse",shotFootImpulse);
        out.putDouble("firstShotContact",firstShotContact); out.putDouble("maximumFootForce",maximumFootForce);
        out.putBoolean("shotContact",shotContact); out.putBoolean("written",written); out.putString("failure",failure); out.putString("fileFailure",fileFailure);
        out.putBoolean("ballWasMissing",ballWasMissing); out.putInt("ballWaitSteps",ballWaitSteps); out.putLong("totalBallWaitSteps",totalBallWaitSteps);
        putJsonEntries(out,"trace",trace); putJsonEntries(out,"changes",changes);
        if(goalCrossing!=null) out.putString("goalCrossing",goalCrossing.toString());
        return out;
    }
    public static CornerApproach restore(NbtCompound in) {
        CornerApproach task=new CornerApproach(BlockPos.fromLong(in.getLong("center")),in.getUuid("ballId"),in.getUuid("runId"));
        task.state=State.valueOf(in.getString("state")); task.steps=in.getLong("steps"); task.stateStarted=in.getLong("stateStarted"); task.stableSteps=in.getLong("stableSteps");
        task.firstNativeTime=in.getDouble("firstNativeTime"); task.lastNativeTime=in.getDouble("lastNativeTime");
        task.initialRobot=get(in,"initialRobot"); task.initialBall=get(in,"initialBall"); task.previousRobot=get(in,"previousRobot"); task.previousBall=get(in,"previousBall");
        task.robotPath=in.getDouble("robotPath"); task.maximumBallSpeed=in.getDouble("maximumBallSpeed"); task.minimumUpright=in.getDouble("minimumUpright");
        task.shootStarted=in.getDouble("shootStarted"); task.shotImpulseBaseline=in.getDouble("shotImpulseBaseline"); task.shotFootImpulse=in.getDouble("shotFootImpulse");
        task.firstShotContact=in.getDouble("firstShotContact"); task.maximumFootForce=in.getDouble("maximumFootForce");
        task.shotContact=in.getBoolean("shotContact"); task.written=in.getBoolean("written"); task.failure=in.getString("failure"); task.fileFailure=in.getString("fileFailure");
        task.ballWasMissing=in.getBoolean("ballWasMissing"); task.ballWaitSteps=in.getInt("ballWaitSteps"); task.totalBallWaitSteps=in.getLong("totalBallWaitSteps");
        task.trace=jsonEntries(in,"trace"); task.changes=jsonEntries(in,"changes");
        if(in.contains("goalCrossing")) task.goalCrossing=JsonParser.parseString(in.getString("goalCrossing")).getAsJsonObject();
        return task;
    }
    private static void put(NbtCompound out,String key,Vec3d value) {if(value!=null){NbtCompound pos=new NbtCompound();pos.putDouble("x",value.x);pos.putDouble("y",value.y);pos.putDouble("z",value.z);out.put(key,pos);}}
    private static void putJsonEntries(NbtCompound out,String key,JsonArray array) {
        NbtList list=new NbtList(); for(var item:array) list.add(NbtString.of(item.toString())); out.put(key,list);
    }
    private static JsonArray jsonEntries(NbtCompound in,String key) {
        JsonArray result=new JsonArray(); NbtList list=in.getList(key,NbtElement.STRING_TYPE);
        for(int i=0;i<list.size();i++) result.add(JsonParser.parseString(list.getString(i))); return result;
    }
    private static Vec3d get(NbtCompound in,String key) {if(!in.contains(key))return null;NbtCompound p=in.getCompound(key);return new Vec3d(p.getDouble("x"),p.getDouble("y"),p.getDouble("z"));}
    private static JsonObject point(Vec3d p) {JsonObject out=new JsonObject();out.addProperty("x",p.x);out.addProperty("y",p.y);out.addProperty("z",p.z);return out;}
    private static Vec3d minecraft(double[] state,Vec3d anchor) {double[] p=Frames.toMinecraft(state[0],state[1],state[2]);return new Vec3d(p[0]+anchor.x,p[1]+anchor.y,p[2]+anchor.z);}
    private static double horizontal(Vec3d a,Vec3d b) {return Math.hypot(a.x-b.x,a.z-b.z);}
    private static double wrap(double a) {return Math.atan2(Math.sin(a),Math.cos(a));}
    private static double clamp(double v,double min,double max) {return Math.max(min,Math.min(max,v));}
    private static double command(double error,double gain,double max,double minimum,double tolerance) {return Math.abs(error)<=tolerance?0:Math.copySign(Math.max(minimum,Math.min(max,Math.abs(error)*gain)),error);}
}
