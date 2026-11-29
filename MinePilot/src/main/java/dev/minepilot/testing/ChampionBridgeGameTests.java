package dev.minepilot.testing;

import dev.minepilot.bridge.LocalBridge;
import dev.minepilot.control.RobotDrive;
import dev.mujobots.MujoBots;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.entity.FootballBallEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import java.util.concurrent.TimeUnit;
import static dev.minepilot.testing.BridgeGameTests.*;

/** Real bridge and player gesture dispatch the installed skill with ownership/leases. */
public final class ChampionBridgeGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests(){return dev.mujobots.testing.PackGameTests.installed(this);}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="t2",tickLimit=100000,batchId="minepilot_champion_skill")
    public void semanticShotOwnershipExpiryCancelDisconnectAndTakeover(TestContext test)throws Exception {
        runSkill(test,"t2");
    }
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=100000,batchId="minepilot_champion_skill_k1")
    public void k1SemanticShotAndPlayerGesture(TestContext test)throws Exception {runSkill(test,"booster_k1");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_t1",tickLimit=100000,batchId="minepilot_champion_skill_t1")
    public void t1SemanticShotAndPlayerGesture(TestContext test)throws Exception {runSkill(test,"booster_t1");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=100000,batchId="minepilot_official_k1",optIn="minepilot.motionAcceptance")
    public void k1OfficialInstalledFootballContract(TestContext test)throws Exception {runSkill(test,"booster_k1","official");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_t1",tickLimit=100000,batchId="minepilot_official_t1",optIn="minepilot.motionAcceptance")
    public void t1OfficialInstalledFootballContract(TestContext test)throws Exception {runSkill(test,"booster_t1","official");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_t1",tickLimit=100000,batchId="minepilot_fancy_t1",optIn="minepilot.t1FancyAcceptance")
    public void t1OfficialFancyKickAdmissionAndCancellation(TestContext test)throws Exception {
        var world=test.getWorld();var server=world.getServer();var bridge=LocalBridge.get(server);bridge.stop();
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(160,0,0);
        var chunks=new java.util.ArrayList<net.minecraft.util.math.ChunkPos>();
        var center=new net.minecraft.util.math.ChunkPos(origin);
        for(int x=center.x-1;x<=center.x+2;x++)for(int z=center.z-1;z<=center.z+2;z++) {
            var c=new net.minecraft.util.math.ChunkPos(x,z);
            if(!world.getForcedChunks().contains(c.toLong())){world.setChunkForced(c.x,c.z,true);chunks.add(c);}
        }
        for(int x=0;x<24;x++)for(int z=0;z<16;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(8,4,8));var robot=RobotRegistry.spawnLive(world,"booster_t1",feet,-90,"official");
        var ball=new FootballBallEntity(MujoBots.BALL,world);ball.setPosition(feet.add(.5,FootballBallEntity.RADIUS,.1));world.spawnEntity(ball);
        server.runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        bridge.start(0);
        run(test,45,()->{
            require(server.submit(()->robot.physicsSteps()>=1000).get(3,TimeUnit.SECONDS),"T1 WALK initialized before fancy request");
            try(var client=new Client(bridge.port())) {
                client.hello(readToken(bridge));String id=robot.getUuidAsString(),ballId=ball.getUuidAsString();
                client.ok("claim","robot",id);
                require(client.ok("football.capabilities","robot",id).getAsJsonObject().getAsJsonObject("actions").has("KICK"),"Fancy provider exposes typed KICK");
                require(client.request("football","robot",id,"action","KICK","ball",ballId,"heading",0,"speed",3,"foot",1)
                    .getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Unsupported native fancy foot is rejected");
                long before=server.submit(robot::ballSkillPolicySteps).get(3,TimeUnit.SECONDS);
                client.ok("football","robot",id,"action","KICK","ball",ballId,"heading",0,"speed",100,"foot",2);
                Thread.sleep(150);
                require(server.submit(()->robot.ballSkillActive()&&robot.ballSkillPolicySteps()>before
                    &&robot.controller().ballSkill().modeLabel().equals("official_t1_fancy_kick")).get(3,TimeUnit.SECONDS),
                    "Bridge executes the distinct native 128-latent fancy actor");
                client.ok("football.cancel","robot",id);Thread.sleep(100);
                require(server.submit(()->!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"Fancy cancellation hands control to WALK");
                client.ok("release","robot",id);
            }
        },()->{bridge.stop();robot.discard();ball.discard();chunks.forEach(c->world.setChunkForced(c.x,c.z,false));});
    }
    private void runSkill(TestContext test,String kind)throws Exception {
        runSkill(test,kind,"");
    }
    private void runSkill(TestContext test,String kind,String motion)throws Exception {
        var world=test.getWorld();var server=world.getServer();var bridge=LocalBridge.get(server);bridge.stop();
        var origin=test.getAbsolutePos(BlockPos.ORIGIN).add(160,0,0);
        var forced=new java.util.ArrayList<net.minecraft.util.math.ChunkPos>();var center=new net.minecraft.util.math.ChunkPos(origin.add(8,4,5));
        for(int x=center.x-1;x<=center.x+1;x++)for(int z=center.z-1;z<=center.z+1;z++)
            if(!world.getForcedChunks().contains(net.minecraft.util.math.ChunkPos.toLong(x,z))){world.setChunkForced(x,z,true);forced.add(new net.minecraft.util.math.ChunkPos(x,z));}
        for(int x=0;x<18;x++)for(int z=0;z<10;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(4,4,4));var robot=RobotRegistry.spawnLive(world,kind,feet,-90,motion);
        server.runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        var ball=new FootballBallEntity(MujoBots.BALL,world);ball.setPosition(feet.add(kind.equals("t2")?2:.7,FootballBallEntity.RADIUS,0));world.spawnEntity(ball);
        var player=test.createMockCreativeServerPlayerInWorld();bridge.start(0);
        run(test,45,()->{
            require(server.submit(()->robot.physicsSteps()>0).get(3,TimeUnit.SECONDS),"Real robot initialized before bridge actions");
            String id=robot.getUuidAsString(),ballId=ball.getUuidAsString();
            try(var client=new Client(bridge.port())) {
                client.hello(readToken(bridge));
                require(client.request("shoot","robot",id,"ball",ballId,"heading",.4,"speed",3).getAsJsonObject("error").get("code").getAsString().equals("not_owner"),"SHOOT requires ownership");
                client.ok("claim","robot",id);
                var football=client.ok("football.capabilities","robot",id).getAsJsonObject();
                require(football.has("actions"),"Typed football capability query is available without guessing model filenames");
                boolean adapted=kind.equals("booster_k1")&&motion.equals("official")
                    &&football.getAsJsonObject("actions").has("PASS");
                boolean adaptedT1=kind.equals("booster_t1")&&motion.equals("official")
                    &&football.getAsJsonObject("actions").has("SHOOT");
                if(!kind.equals("t2")) {
                    var profiles=client.ok("motion.profiles","robot",id).getAsJsonObject();
                    require(profiles.has("selected")&&profiles.has("profiles"),"Bridge exposes the selected control profile");
                    var models=client.ok("football.models","robot",id).getAsJsonArray();
                    long enabled=java.util.stream.StreamSupport.stream(models.spliterator(),false)
                        .filter(model->model.getAsJsonObject().get("runtimeEnabled").getAsBoolean()).count();
                    boolean fancy=adaptedT1&&football.getAsJsonObject("actions").has("KICK");
                    boolean goalie=adaptedT1&&football.getAsJsonObject("actions").has("GOALKEEP");
                    boolean fancyForward=adaptedT1&&football.getAsJsonObject("actions").has("FANCY_FORWARD_KICK");
                    require(enabled==(fancyForward?6:goalie?5:fancy?3:adapted||adaptedT1?2:0),"Only actually adapted actors are enabled for the selected profile");
                    if(fancy)require(client.request("football","robot",id,"action","KICK","ball",ballId,"heading",0,"speed",3,"foot",1)
                        .getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Native fancy trajectory rejects unsupported left foot");
                    if(!motion.isEmpty()) {
                        require(profiles.get("selected").getAsString().equals(motion),"Bridge distinguishes per-entity official profile");
                        require(models.size()==(kind.equals("booster_k1")?12:7),"All pinned official football candidate models are queryable");
                    }
                    if(adapted) {
                        client.ok("football","robot",id,"action","PASS","ball",ballId,"heading",0,"speed",2);
                        Thread.sleep(100);
                        require(server.submit(()->robot.ballSkillActive()&&robot.controller().ballSkill().modeLabel().equals("official_k1_pass")).get(3,TimeUnit.SECONDS),
                            "Adapted PASS executes its distinct official actor");
                        client.ok("football.cancel","robot",id);
                        require(client.request("football","robot",id,"action","SHOOT","ball",ballId,"heading",0,"speed",4,"foot",2)
                            .getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Unsupported selected foot is rejected at admission");
                    } else if(adaptedT1&&football.getAsJsonObject("actions").has("PASS")) {
                        client.ok("football","robot",id,"action","PASS","ball",ballId,"heading",0,"speed",100);
                        require(server.submit(()->robot.ballSkillActive()&&robot.controller().ballSkill().modeLabel().equals("mujoverse_t1_short_pass"))
                            .get(3,TimeUnit.SECONDS),"T1 PASS is routed to the explicitly calibrated adapter");
                        client.ok("football.cancel","robot",id);
                    } else require(client.request("football","robot",id,"action","PASS","ball",ballId,"heading",0,"speed",2)
                        .getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Unadapted PASS never falls back to SHOOT");
                }
                if(!robot.capabilities().shooting()) {
                    require(client.request("shoot","robot",id,"ball",ballId,"heading",.4,"speed",3).getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Absent installed skill is reported");
                    client.ok("release","robot",id);return;
                }
                long beforeShot=server.submit(robot::ballSkillPolicySteps).get(3,TimeUnit.SECONDS);
                client.ok("shoot","robot",id,"ball",ballId,"heading",.4,"speed",100);
                Thread.sleep(150);
                long afterShot=server.submit(robot::ballSkillPolicySteps).get(3,TimeUnit.SECONDS);
                require(afterShot>beforeShot,"Bridge executes actual installed BallSkill policy, including finite completion: "+beforeShot+" -> "+afterShot);
                client.ok("walk","robot",id,"vx",0,"vy",0,"yaw",0);Thread.sleep(100);
                require(server.submit(()->!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"WALK cancels a skill");
                long beforeTyped=server.submit(robot::ballSkillPolicySteps).get(3,TimeUnit.SECONDS);
                client.ok("football","robot",id,"action","SHOOT","ball",ballId,"heading",0,"speed",3,"foot",adapted||adaptedT1?0:1);
                Thread.sleep(100);
                require(server.submit(()->robot.ballSkillActive()||robot.ballSkillPolicySteps()>beforeTyped).get(3,TimeUnit.SECONDS),
                    "Typed request activates the installed skill or completes its finite trajectory");
                client.ok("football.cancel","robot",id);Thread.sleep(100);
                require(server.submit(()->!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"Explicit typed cancellation returns control to WALK");
                client.ok("shoot","robot",id,"ball",ballId,"heading",0,"speed",3);Thread.sleep(750);
                require(server.submit(()->!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"Unrefreshed shot expires after 500ms");
                client.ok("shoot","robot",id,"ball",ballId,"heading",0,"speed",3);Thread.sleep(100);
                require(server.submit(()->{
                    player.teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
                    return RobotDrive.acquire(robot,player)&&!robot.ballSkillActive();
                }).get(3,TimeUnit.SECONDS),"Player takeover ends agent skill through normal release");
                var ready=new java.util.concurrent.CompletableFuture<Boolean>();
                server.submit(()->{
                    long start=robot.physicsSteps();
                    robot.referee().refereeReset(feet,-90);
                    ball.refereePlace(feet.add(.65,FootballBallEntity.RADIUS,0));
                    test.runAtEveryTick(()->{
                        if(!ready.isDone()&&robot.physicsSteps()-start>=1000)ready.complete(robot.observation().upright()>.9);
                    });
                }).get(3,TimeUnit.SECONDS);
                require(ready.get(5,TimeUnit.SECONDS),"Independent player-gesture fixture is upright after referee restart");
                var gesture=new java.util.concurrent.CompletableFuture<Boolean>();
                server.submit(()->{
                    var drive=RobotDrive.get(robot);long session=drive.status().getLong("session"),start=robot.physicsSteps();
                    // A fresh UI task starts with a referee-placed nearby ball.
                    ball.refereePlace(robot.getPos().add(.65,-robot.standingHeight()+FootballBallEntity.RADIUS,0));
                    long[] sequence={0};boolean[] finished={false};
                    long firstInference=robot.ballSkillPolicySteps();
                    test.runAtEveryTick(()->{
                        if(finished[0])return;
                        drive.receive(player,new dev.minepilot.control.DrivePayload(robot.getId(),session,++sequence[0],
                            dev.minepilot.control.DrivePayload.SHOOT,0,0,0,feet.x+10,feet.y,feet.z,ball.getId(),3));
                        if(robot.physicsSteps()-start>=100){
                            finished[0]=true;
                            if(robot.ballSkillPolicySteps()>firstInference&&drive.status().getString("mode").equals("SHOOT"))gesture.complete(true);
                            else gesture.completeExceptionally(new IllegalStateException("Gesture did not execute: before="+firstInference
                                +", after="+robot.ballSkillPolicySteps()+", upright="+robot.observation().upright()+", drive="+drive.status()));
                        }
                    });
                }).get(3,TimeUnit.SECONDS);
                require(gesture.get(3,TimeUnit.SECONDS),"Player SHOOT gesture executes the installed native skill");
                server.submit(()->{player.stopRiding();robot.releaseControl("Fixture player left");}).get(3,TimeUnit.SECONDS);
            }
            try(var client=new Client(bridge.port())) {
                client.hello(readToken(bridge));client.ok("claim","robot",id);
                client.ok("shoot","robot",id,"ball",ballId,"heading",0,"speed",3);Thread.sleep(100);
            }
            Thread.sleep(150);
            require(server.submit(()->robot.controlSource()==null&&!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"Disconnect releases skill ownership");
            if(kind.equals("booster_t1")&&motion.equals("official"))try(var client=new Client(bridge.port())){
                client.hello(readToken(bridge));client.ok("claim","robot",id);
                var actions=client.ok("football.capabilities","robot",id).getAsJsonObject().getAsJsonObject("actions");
                for(String action:java.util.List.of("GOALKEEP","FANCY_FORWARD_KICK")){
                    if(!actions.has(action))continue;
                    require(client.request("football","robot",id,"action",action,"ball",ballId,"heading",0,"speed",3,"foot",1)
                        .getAsJsonObject("error").get("code").getAsString().equals("unsupported"),"Unsupported selected foot rejected for "+action);
                    client.ok("football","robot",id,"action",action,"ball",ballId,"heading",0,"speed",100,"foot",0);
                    require(server.submit(()->robot.ballSkillActive()&&robot.controller().ballSkill().save().getString("mode").equals(action))
                        .get(3,TimeUnit.SECONDS),"Bridge preserves the distinct "+action+" contract");
                    client.ok("football.cancel","robot",id);
                    require(server.submit(()->!robot.ballSkillActive()).get(3,TimeUnit.SECONDS),"Explicit cancellation releases "+action);
                }
                client.ok("release","robot",id);
            }
        },()->{bridge.stop();player.stopRiding();player.discard();robot.discard();ball.discard();for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);});
    }
}
