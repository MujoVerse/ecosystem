package dev.minearena.testing;

import dev.minearena.MineArena;
import dev.minearena.MineArenaState;
import dev.minearena.football.FootballMatch;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public final class ChampionReviewGameTests implements FabricGameTest {
    private static FootballMatch restartMatch;
    private static FootballMatch walkingMatch;
    private static FootballMatch pickupMatch;
    private static AutoCloseable pickupKnockListener;
    private static final java.util.List<net.minecraft.util.math.ChunkPos> pickupForced=new java.util.ArrayList<>();
    private static final java.util.List<net.minecraft.util.math.ChunkPos> walkingForced=new java.util.ArrayList<>();
    @net.minecraft.test.AfterBatch(batchId="minearena_champion_pickup")
    public static void clearPickupMatch(net.minecraft.server.world.ServerWorld world) {
        clearPickupState(world);
    }
    @net.minecraft.test.AfterBatch(batchId="minearena_champion_pickup_g1")
    public static void clearG1PickupMatch(net.minecraft.server.world.ServerWorld world) {
        clearPickupState(world);
    }
    private static void clearPickupState(net.minecraft.server.world.ServerWorld world) {
        var state=MineArenaState.get(world);var owned=pickupMatch;pickupMatch=null;
        if(pickupKnockListener!=null){try{pickupKnockListener.close();}catch(Exception e){throw new IllegalStateException(e);}pickupKnockListener=null;}
        if(owned!=null&&state.match==owned){owned.removeOwnedEntities(world);state.match=null;state.markDirty();}
        for(var chunk:pickupForced)world.setChunkForced(chunk.x,chunk.z,false);pickupForced.clear();
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=2400,batchId="minearena_champion_pickup")
    public void fallenK1UsesInstalledRecoveryOrPickupThenReentersUpright(TestContext test) {
        runPickup(test,"booster_k1");
    }
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="g1",tickLimit=1200,batchId="minearena_champion_pickup_g1")
    public void fallenG1IsOfficiallyPickedUpThenReentersUpright(TestContext test) {
        runPickup(test,"g1");
    }
    private void runPickup(TestContext test,String id) {
        var world=test.getWorld();var container=MineArenaState.get(world);
        test.assertTrue(container.match==null,"Fixture requires a fresh match container");
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(15360,0,0);var center=new net.minecraft.util.math.ChunkPos(origin);
        for(int x=center.x-1;x<=center.x+1;x++)for(int z=center.z-1;z<=center.z+1;z++) {
            var chunk=new net.minecraft.util.math.ChunkPos(x,z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);pickupForced.add(chunk);}
        }
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(origin);});
        var match=FootballMatch.create(world,origin,java.util.Collections.nCopies(2,id),
            java.util.Collections.nCopies(2,FootballMatch.Slot.CHAMPION),dev.minearena.arena.ArenaLayout.ADULT,true);
        container.match=match;pickupMatch=match;container.markDirty();
        int[] phase={0};long[] knockedAt={-1};Vec3d[] returnedAt={null};boolean[] knock={false},sawRecovery={false},selfRecovered={false};
        pickupKnockListener=dev.mujocraft.world.PhysicsWorld.addStepListener((w,nativePhysics,step,time)->{
            if(w!=world||!knock[0])return;knock[0]=false;
            var robot=(dev.mujobots.entity.RobotEntity)world.getEntity(match.players().getFirst().robot);
            var nativeState=nativePhysics.state(robot.model().qualified(robot.rootBody()));
            nativeState[3]=Math.sqrt(.5);nativeState[4]=Math.sqrt(.5);nativeState[5]=0;nativeState[6]=0;
            java.util.Arrays.fill(nativeState,7,nativeState.length,0);
            nativePhysics.setState(robot.model().qualified(robot.rootBody()),nativeState);knockedAt[0]=step;phase[0]=2;
        });
        test.runAtEveryTick(()->{
            if(test.getTick()%200==0) {
                var first=world.getEntity(match.players().getFirst().robot);
                if(first instanceof dev.mujobots.entity.RobotEntity robot)dev.minearena.MineArena.LOGGER.info(
                    "Champion fall diagnostic tick={} phase={} gc={} waiting={} steps={} upright={} recovery={} pickups={} fallen={}",
                    test.getTick(),phase[0],match.state().state(),match.waiting(),robot.physicsSteps(),robot.uprightCosine(),
                    robot.recoveryStatus(),match.players().getFirst().pickups,match.players().getFirst().fallenSteps);
            }
            if(phase[0]==0) {
                if(match.players().stream().anyMatch(p->!(world.getEntity(p.robot) instanceof dev.mujobots.api.PhysicalRobot r)||r.physicsSteps()<500))return;
                for(var p:match.players()) {
                    var robot=(dev.mujobots.api.ControllableRobot)world.getEntity(p.robot);
                    test.assertTrue(robot.claimControl(new dev.mujobots.api.RobotControlSource(){public void beforeStep(dev.mujobots.api.RobotControlContext c){c.walk(phase[0]>=3&&p.team==1?.3:0,0,0);}}),"Stationary champion source claimed");
                }
                phase[0]=1;
            }
            var p=match.players().getFirst();var robot=(dev.mujobots.entity.RobotEntity)world.getEntity(p.robot);
            var physics=dev.mujocraft.world.PhysicsWorld.get(world);
            if(phase[0]==1&&match.state().state()==3) {
                test.assertTrue(Math.abs(robot.observation().yaw())<.15,"Home robot physically faces +X at showcase spawn");
                var away=(dev.mujobots.api.ControllableRobot)world.getEntity(match.players().get(1).robot);
                test.assertTrue(Math.abs(Math.abs(away.observation().yaw())-Math.PI)<.15,"Away robot physically faces -X at showcase spawn");
                knock[0]=true;return;
            }
            int penalty=match.state().team(1).players().getFirst().penalty();
            if(phase[0]==2) {
                var recovery=robot.recoveryStatus();
                sawRecovery[0]|=recovery.ownsBody();
                if(robot.capabilities().recovery()&&sawRecovery[0]
                        &&recovery.state()==dev.mujobots.api.RobotRecoveryStatus.State.READY
                        &&robot.uprightCosine()>.9&&penalty==0) {
                    test.assertTrue(p.pickups==0&&recovery.policySteps()>0,"Installed controller physically recovers before referee pickup");
                    returnedAt[0]=robot.getPos();selfRecovered[0]=true;phase[0]=4;
                    dev.minearena.MineArena.LOGGER.info("Champion fall acceptance {}: native self-recovery, no referee pickup",id);
                    return;
                }
            }
            if(phase[0]==2&&penalty==6&&robot.uprightCosine()>.9) {
                test.assertTrue(p.pickups==1&&p.fallenSteps>=2500,"Five fallen seconds precede the recorded pick-up");
                test.assertTrue(physics.substeps()-knockedAt[0]>=2500,"No premature pick-up");
                test.assertTrue(!match.motionAllowed(p.robot),"Official GC penalty blocks motion");
                test.assertTrue(Math.abs(robot.getZ()-(match.field().centerTop().z-match.field().width()/2-1))<.1,"Upright penalized robot is on sideline");
                test.assertTrue(match.save().getCompound("gc").getList("journal",10).size()>=5,"GC journal records pick-up and timer start");
                phase[0]=3;return;
            }
            if(phase[0]==3&&penalty==0) {
                test.assertTrue(robot.uprightCosine()>.9&&match.motionAllowed(p.robot),"Official unpenalize restores upright play");
                returnedAt[0]=robot.getPos();phase[0]=4;
            }
            if(phase[0]==4&&robot.getPos().distanceTo(returnedAt[0])>.2) {
                test.assertTrue(p.pickups==(selfRecovered[0]?0:1)&&robot.uprightCosine()>.9,
                    "Same robot moves again after installed recovery or one visible pick-up");test.complete();
            }
        });
    }

    @net.minecraft.test.AfterBatch(batchId="minearena_champion_walking")
    public static void clearWalkingMatch(net.minecraft.server.world.ServerWorld world) {
        var owned=walkingMatch;walkingMatch=null;
        var state=MineArenaState.get(world);
        if(owned!=null&&state.match==owned){owned.removeOwnedEntities(world);state.match=null;state.markDirty();}
        for(var chunk:walkingForced)world.setChunkForced(chunk.x,chunk.z,false);walkingForced.clear();
    }

    @net.minecraft.test.AfterBatch(batchId="minearena_champion_restarts")
    public static void clearRestartMatch(net.minecraft.server.world.ServerWorld world) {
        var owned=restartMatch;restartMatch=null;
        if(owned==null)return;
        var state=MineArenaState.get(world);
        if(state.match==owned){owned.removeOwnedEntities(world);state.match=null;state.markDirty();}
    }

    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests(){return dev.mujobots.testing.PackGameTests.installed(this);}

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=500,batchId="minearena_champion_walking")
    public void builtinK1sPursueTheVisibleBallWithInstalledSkills(TestContext test) {
        var world=test.getWorld();var state=MineArenaState.get(world);
        test.assertTrue(state.match==null,"Fixture requires a fresh match container");
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(14336,0,0);var center=new net.minecraft.util.math.ChunkPos(origin);
        for(int x=center.x-1;x<=center.x+1;x++)for(int z=center.z-1;z<=center.z+1;z++) {
            var chunk=new net.minecraft.util.math.ChunkPos(x,z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);walkingForced.add(chunk);}
        }
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(origin);});
        var match=FootballMatch.create(world,origin,
            java.util.Collections.nCopies(2,"booster_k1"),java.util.Collections.nCopies(2,FootballMatch.Slot.BUILTIN),
            dev.minearena.arena.ArenaLayout.ADULT,true);
        state.match=match;walkingMatch=match;state.markDirty();
        Vec3d[] initial=new Vec3d[2];double[] initialDistance=new double[2];boolean[] pursuing=new boolean[2];
        test.runAtEveryTick(()->{
            var ball=world.getEntity(match.ballId());if(ball==null||match.robotState().state()!=3)return;
            for(int i=0;i<2;i++) {
                var player=match.players().get(i);
                if(!(world.getEntity(player.robot) instanceof dev.mujobots.entity.RobotEntity robot)||robot.physicsSteps()==0||!match.motionAllowed(player.robot))continue;
                test.assertTrue(robot.capabilities().shooting(),"K1 advertises its installed kick while approaching");
                double distance=Math.hypot(robot.getX()-ball.getX(),robot.getZ()-ball.getZ());
                if(initial[i]==null){initial[i]=robot.getPos();initialDistance[i]=distance;}
                // The API regression guarantees pursuit. Foot contact is a measured
                // match outcome, not a guaranteed result of this builtin strategy.
                if(robot.walkCommand()[0]>0&&robot.getPos().distanceTo(initial[i])>.3&&distance<initialDistance[i]-.3)pursuing[i]=true;
            }
            if(pursuing[0]&&pursuing[1]) {
                dev.mujobots.MujoBots.LOGGER.info("Builtin K1 walking-ball regression: both robots pursued the ball with native movement and positive WALK");
                test.complete();
            }
        });
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=60,batchId="minearena_champion_errors")
    public void commandsReturnLocalizedFailuresForExistingMatchAndInvalidSlots(TestContext test)throws Exception {
        var world=test.getWorld();var state=MineArenaState.get(world);
        test.assertTrue(state.match==null,"Fixture requires a fresh match container");
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(11264,0,0);
        var source=world.getServer().getCommandSource().withWorld(world).withPosition(Vec3d.of(origin)).withLevel(2);
        var dispatcher=world.getServer().getCommandManager().getDispatcher();
        FootballMatch owned=MineArena.stageShowcase(world,origin);
        try {
            test.assertTrue(dispatcher.execute("minearena showcase champion",source)==0,"Existing match has explicit command failure");
            test.assertTrue(dispatcher.execute("minearena match slot away 1 nonsense",source)==0,"Bad controller has explicit command failure");
            test.assertTrue(dispatcher.execute("minearena match slot away 5 builtin",source)==0,"Missing player has explicit command failure");
            test.assertTrue(dispatcher.execute("minearena match slot nowhere 1 builtin",source)==0,"Bad team has explicit command failure");
            test.assertTrue(dispatcher.execute("minearena match slot away 3 builtin",source)==1,"Valid slot change still succeeds");
            test.assertTrue(dispatcher.execute("minearena match lasttouch home",source)==0,"No pending last-touch decision returns translated failure");
            test.assertTrue(dispatcher.execute("minearena roster home 1 bad-color",source)==0,"Invalid roster colour returns translated failure");
            test.assertTrue(dispatcher.execute("minearena roster home 9 123456",source)==0,"Missing appearance slot returns translated failure");
            try {
                dispatcher.execute("minearena match goal nowhere",source);
                throw new AssertionError("Invalid team must return a command error");
            }catch(com.mojang.brigadier.exceptions.CommandSyntaxException error) {
                test.assertTrue(error.getRawMessage() instanceof net.minecraft.text.Text text&&text.getContent() instanceof net.minecraft.text.TranslatableTextContent translated&&translated.getKey().equals("message.minearena.match.invalid_team"),"Other match commands preserve the translated invalid-team error");
            }
            test.complete();
        }finally{owned.removeOwnedEntities(world);if(state.match==owned){state.match=null;state.markDirty();}}
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=360,batchId="minearena_champion_restarts")
    public void successiveBallOutRestartsEachWaitForTheirOwnTwoSeconds(TestContext test) {
        var world=test.getWorld();var state=MineArenaState.get(world);
        test.assertTrue(state.match==null,"Fixture requires a fresh match container");
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(12288,0,0);
        var match=FootballMatch.create(world,origin,java.util.Collections.nCopies(6,"booster_k1"),
            java.util.Collections.nCopies(6,FootballMatch.Slot.CHAMPION),dev.minearena.arena.ArenaLayout.ADULT,true);
        state.match=match;restartMatch=match;state.markDirty();
        int[] phase={0};long[] playingAt={-1},restartAt={-1},resumedAt={-1},unknownAt={-1};boolean[] claimed={false};
        test.runAtEveryTick(()->{
            if(!claimed[0]) {
                if(match.players().stream().anyMatch(player->!(world.getEntity(player.robot) instanceof dev.mujobots.api.PhysicalRobot robot)||robot.physicsSteps()==0))return;
                // Far-chunk entities initialize asynchronously. Keep the match waiting until
                // all six real bodies can accept stationary sources and avoid native touches.
                for(var player:match.players())test.assertTrue(((dev.mujobots.api.ControllableRobot)world.getEntity(player.robot)).claimControl(
                    new dev.mujobots.api.RobotControlSource(){public void beforeStep(dev.mujobots.api.RobotControlContext context){context.walk(0,0,0);}}),"Reserved champion seat accepts a stationary source");
                claimed[0]=true;
            }
            long step=dev.mujocraft.world.PhysicsWorld.get(world).substeps();
            if(phase[0]==0) {
                if(match.state().state()!=3)return;
                if(playingAt[0]<0)playingAt[0]=step;
                if(step-playingAt[0]<1100)return;
            }else if(phase[0]==3) {
                if(step-resumedAt[0]<500)return;
            }
            if(phase[0]==0||phase[0]==3) {
                var ball=(dev.mujobots.entity.FootballBallEntity)world.getEntity(match.ballId());
                double r=dev.mujobots.entity.FootballBallEntity.RADIUS;
                ball.refereePlace(match.field().fieldPosition(0,match.field().width()/2+.5+r+.25).add(0,r,0));
                phase[0]++;return;
            }
            if(phase[0]==1||phase[0]==4) {
                if(!match.state().stopped()||!match.notice().startsWith("Ball out:"))return;
                if(unknownAt[0]<0)unknownAt[0]=step;
                test.assertTrue(match.save().getInt("restartSide")==-1,"Unknown-touch stop cannot reuse the prior restart side");
                if(step-unknownAt[0]<1100){test.assertTrue(match.state().stopped(),"Unknown-touch stop stays stopped beyond the automatic resume window");return;}
                unknownAt[0]=-1;
                match.lastTouch(world,1);restartAt[0]=step;phase[0]++;
                test.assertTrue(match.state().stopped(),"Identified last touch installs a stopped official restart");return;
            }
            long elapsed=step-restartAt[0];
            if(elapsed<1000) {
                test.assertTrue(match.state().stopped(),"Each restart keeps its full 1000-substep wait, elapsed="+elapsed);return;
            }
            if(match.state().stopped()) {
                test.assertTrue(elapsed<=1050,"Restart automatically resumes after its own two-second wait");return;
            }
            test.assertTrue(match.state().state()==3,"Resume preserves official PLAYING state");
            if(phase[0]==2){resumedAt[0]=step;phase[0]=3;}
            else{phase[0]=6;test.complete();}
        });
    }
}
