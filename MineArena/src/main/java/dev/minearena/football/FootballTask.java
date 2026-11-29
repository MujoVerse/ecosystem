package dev.minearena.football;

import dev.minearena.arena.*;
import dev.mujobots.MujoBots;
import dev.mujobots.api.*;
import dev.mujobots.entity.*;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import java.nio.file.Path;
import java.util.*;

/** One task and control claim for any installed walking robot, selected through capabilities. */
public final class FootballTask implements InterruptibleRobotControlSource {
    public enum State { SETTLE_START, APPROACH, FINE_ALIGN, DRIBBLE, ALIGN_SHOT, SETTLE_SHOT, SHOOT, FOLLOW_BALL, GOAL, FAILED, CANCELLED }
    private static final Map<ServerWorld,Map<UUID,FootballTask>> TASKS=new WeakHashMap<>();
    private final FootballApproach approach;
    private FootballTask(FootballApproach approach) {this.approach=approach;}
    public static Map<UUID,FootballTask> tasks(ServerWorld world) {return TASKS.computeIfAbsent(world,w->new LinkedHashMap<>());}
    public static FootballTask get(Entity robot) {return robot.getWorld() instanceof ServerWorld world?tasks(world).get(robot.getUuid()):null;}
    public static void unload(ServerWorld world) {tasks(world).values().forEach(t->t.releaseTickets(world));TASKS.remove(world);}
    public static String defaultRobot(boolean dribble) {
        return RobotRegistry.all().stream().filter(r->r.live()&&r.capabilities().walking()
                &&(dribble?r.dribble():FootballMatch.admissionFailure(r.id())==null
                    &&(r.capabilities().shooting()||r.dribble())))
            .sorted(Comparator.comparing(RobotDefinition::dribble).thenComparing(RobotDefinition::id))
            .map(RobotDefinition::id).findFirst().orElseThrow(()->new IllegalArgumentException("Install a robot pack with the required football capabilities"));
    }
    public static boolean available() {
        try{defaultRobot(false);return true;}catch(IllegalArgumentException missing){return false;}
    }
    public static RobotEntity start(ServerWorld world,BlockPos center) {return start(world,center,defaultRobot(false));}
    public static RobotEntity start(ServerWorld world,BlockPos center,String robotId) {
        return start(world,center,robotId,DribbleApproach.Parameters.defaults());
    }
    public static RobotEntity start(ServerWorld world,BlockPos center,String robotId,DribbleApproach.Parameters parameters) {
        RobotEntity robot=RobotRegistry.create(world,robotId);
        if(!robot.capabilities().walking()
            ||!robot.capabilities().shooting()&&!robot.definition().dribble())
            throw new IllegalArgumentException("Robot "+robotId+" does not supply the required football ball skill");
        boolean dribble=robot.definition().dribble()&&robot.dribble()!=null;
        if(dribble&&parameters.usesAmp())robot.dribble().configurePlant(Path.of(parameters.ampBundle()));
        ArenaLayout field=ArenaScene.build(world,center);removeAt(world,center);
        var ball=new FootballBallEntity(MujoBots.BALL,world);
        FootballApproach run;
        if(dribble) {
            ball.setPosition(field.fieldPosition(parameters.initialBallX(),0).add(0,FootballBallEntity.RADIUS,0));
            robot.spawnAt(field.fieldPosition(parameters.initialBallX()-parameters.initialRobotGap(),parameters.initialRobotZ()),-90);
            run=new DribbleApproach(center,ball.getUuid(),UUID.randomUUID(),parameters);
        } else {
            ball.setPosition(field.ballCenter(FootballBallEntity.RADIUS));
            Vec3d from=field.corner(),staging=field.fieldPosition(-1,.1);
            double yaw=Math.atan2(-(staging.z-from.z),staging.x-from.x);
            robot.spawnAt(from,(float)(-90-Math.toDegrees(yaw)));
            run=new CornerApproach(center,ball.getUuid(),UUID.randomUUID());
        }
        world.spawnEntity(ball);world.spawnEntity(robot);
        var task=new FootballTask(run);tasks(world).put(robot.getUuid(),task);task.attach(robot);ball.observeFeet(robot);
        return robot;
    }
    public static void removeAt(ServerWorld world,BlockPos center) {
        for(var entry:List.copyOf(tasks(world).entrySet())) {
            var task=entry.getValue();var robot=world.getEntity(entry.getKey());
            if(robot==null||!task.center().equals(center))continue;
            task.cancel();var ball=world.getEntity(task.ballId());if(ball!=null)ball.discard();robot.discard();tasks(world).remove(entry.getKey());
        }
    }
    public void attach(Entity entity) {if(entity instanceof RobotEntity robot)approach.attach(robot,this);}
    @Override public void beforeStep(RobotControlContext context) {approach.beforeStep(context);}
    @Override public void released(String reason) {approach.released(reason);}
    public void cancel() {approach.cancel();}
    public void cancel(Entity ignored) {cancel();}
    public void releaseTickets(ServerWorld world) {approach.releaseTickets(world);}
    public BlockPos center() {return approach.center();}
    public UUID ballId() {return approach.ballId();}
    public boolean goal() {return approach.goal();}
    public boolean finished() {return approach.finished();}
    public double elapsed() {return approach.elapsed();}
    public State state() {return State.valueOf(receipt().get("state").getAsString());}
    public boolean dribbleQualified() {return approach instanceof DribbleApproach dribble&&dribble.dribbleQualified();}
    public com.google.gson.JsonObject receipt() {return approach.receipt();}
    public NbtCompound save() {
        var state=approach.save();state.putString("approach",approach instanceof DribbleApproach?"dribble":"corner");return state;
    }
    public static FootballTask restore(NbtCompound state) {
        return new FootballTask(state.getString("approach").equals("dribble")?DribbleApproach.restore(state):CornerApproach.restore(state));
    }
}
