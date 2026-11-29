package dev.mujobots.testing;

import com.google.gson.GsonBuilder;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.PolicyController;
import dev.mujobots.entity.*;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.nio.file.*;
import java.util.*;

/** Actual official actors through the normal entity/controller/contact path. */
public final class OfficialFootballGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=650,batchId="official_k1_shoot",pack="booster_k1",optIn="mujobots.officialFootballAcceptance")
    public void k1OfficialShootContactRestoreAndWalk(TestContext context){run(context,FootballAction.SHOOT,-90);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=650,batchId="official_k1_pass",pack="booster_k1",optIn="mujobots.officialFootballAcceptance")
    public void k1OfficialPassRotatedContactRestoreAndWalk(TestContext context){run(context,FootballAction.PASS,0);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=5000,batchId="official_t1_shoot",pack="booster_t1",optIn="mujobots.officialFootballAcceptance")
    public void t1OfficialShootContactRestoreAndWalk(TestContext context){runT1(context,FootballAction.SHOOT);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=5000,batchId="official_t1_fancy",pack="booster_t1",optIn="mujobots.t1FancyAcceptance")
    public void t1OfficialFancyKickContactRestoreAndWalk(TestContext context){runT1(context,FootballAction.KICK);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=6000,batchId="official_t1_goalie_left",pack="booster_t1",optIn="mujobots.t1GoalieAcceptance")
    public void t1OfficialGoalieLeftInterceptRestoreAndWalk(TestContext context){runGoalie(context,true);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=6000,batchId="official_t1_goalie_right",pack="booster_t1",optIn="mujobots.t1GoalieAcceptance")
    public void t1OfficialGoalieRightInterceptRestoreAndWalk(TestContext context){runGoalie(context,false);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=5000,batchId="official_t1_pass",pack="booster_t1",optIn="mujobots.t1PassAcceptance")
    public void t1ShortPassContactRestoreAndWalk(TestContext context){runT1(context,FootballAction.PASS);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=5000,batchId="official_t1_fancy_forward",pack="booster_t1",optIn="mujobots.t1FancyForwardAcceptance")
    public void t1FancyForwardContactRestoreAndWalk(TestContext context){runT1(context,FootballAction.FANCY_FORWARD_KICK);}

    private static void run(TestContext context,FootballAction action,float spawnYaw) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(640,0,0);
        var centre=new ChunkPos(origin);var chunks=new ArrayList<ChunkPos>();
        for(int x=centre.x-1;x<=centre.x+3;x++)for(int z=centre.z-1;z<=centre.z+3;z++) {
            var chunk=new ChunkPos(x,z);if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);chunks.add(chunk);}
        }
        for(int x=0;x<38;x++)for(int z=0;z<38;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(15,4,15));double heading=Math.toRadians(-spawnYaw-90);
        RobotEntity[] robot={RobotRegistry.spawnLive(world,"booster_k1",feet,spawnYaw,"official")};
        var ball=new FootballBallEntity(dev.mujobots.MujoBots.BALL,world);
        ball.setPosition(feet.add(.24*Math.cos(heading),FootballBallEntity.RADIUS,-.24*Math.sin(heading)));world.spawnEntity(ball);
        ball.observeFeet(robot[0]);double[] peak={0},error={180},minimum={1},skillImpulse={0};long[] started={-1},walkAt={-1};
        boolean[] restored={false},done={false};Vec3d[] walkStart={null};var trace=new ArrayList<Map<String,Object>>();
        var listener=PhysicsWorld.addStepListener((w,physics,step,time)->{
            if(w!=world||done[0]||robot[0].isRemoved()||robot[0].physicsSteps()==0||started[0]<0)return;
            minimum[0]=Math.min(minimum[0],robot[0].uprightCosine());
            ball.sampleFootContacts(physics);
            double[] b=physics.state(ball.bodyName());
            if(walkAt[0]<0&&ball.firstFootContactTime()>=0) {
                double speed=Math.hypot(b[7],b[8]);
                if(speed>peak[0]){peak[0]=speed;error[0]=Math.toDegrees(Math.abs(Math.atan2(Math.sin(Math.atan2(b[8],b[7])-heading),Math.cos(Math.atan2(b[8],b[7])-heading))));}
            }
        });
        Runnable cleanup=()->{robot[0].discard();ball.discard();try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
            chunks.forEach(c->world.setChunkForced(c.x,c.z,false));};
        context.runAtEveryTick(()->{
            if(done[0])return;
            try {
                var policy=(PolicyController)robot[0].controller();
                if(robot[0].physicsSteps()<1000)return;
                if(started[0]<0) {
                    context.assertTrue(policy.footballCapabilities().supports(action),"Named installed official provider advertises actual action");
                    var selected=RobotMotionProfiles.select(robot[0].definition(),"official");
                    context.assertTrue(FootballModels.candidates(selected).stream().filter(FootballModels.Candidate::runtimeEnabled).count()==2,
                        "Source inventory identifies exactly two adapted actors for the official profile");
                    context.assertTrue(!policy.footballCapabilities().supports(FootballAction.GOALKEEP),"Unadapted goalie is absent");
                    context.assertTrue(!policy.requestFootball(new FootballRequest(action,ball.getUuid(),heading,4,2)),"Unsupported selected foot is rejected before mutation");
                    context.assertTrue(policy.requestFootball(new FootballRequest(action,ball.getUuid(),heading,4,0)),"Typed request activates actual official model");
                    started[0]=robot[0].physicsSteps();return;
                }
                if(!restored[0]&&robot[0].physicsSteps()-started[0]>=400) {
                    var old=robot[0];var saved=old.writeNbt(new NbtCompound());
                    var replacement=RobotRegistry.create(world,"booster_k1","official");replacement.readNbt(saved);
                    context.assertTrue(Arrays.equals(old.nativeSnapshot(),replacement.nativeSnapshot()),"Active skill reload retains native state");
                    old.discard();robot[0]=replacement;world.spawnEntity(replacement);ball.observeFeet(replacement);restored[0]=true;return;
                }
                if(context.getTick()%10==0)trace.add(Map.of("nativeSteps",robot[0].physicsSteps(),
                    "upright",robot[0].uprightCosine(),"peakBallSpeed",peak[0],"skill",policy.ballSkill().modeLabel()));
                if(walkAt[0]<0&&robot[0].physicsSteps()-started[0]>=2000) {
                    skillImpulse[0]=ball.footImpulse();
                    policy.stopMotion();context.assertTrue(!policy.ballSkillActive(),"Cancellation releases official football");
                    walkAt[0]=robot[0].physicsSteps();walkStart[0]=robot[0].getPos();policy.walk(.35,0,0);return;
                }
                if(walkAt[0]<0||robot[0].physicsSteps()-walkAt[0]<1500)return;
                double displacement=robot[0].getPos().subtract(walkStart[0]).horizontalLength();
                var row=new LinkedHashMap<String,Object>();
                row.put("action",action.name());row.put("provider","booster_official_k1");row.put("officialWeightsExecuted",true);
                row.put("peakPostContactBallSpeed",peak[0]);row.put("directionErrorDegrees",error[0]);row.put("footImpulse",skillImpulse[0]);
                row.put("measurementWindow","Football active only; subsequent WALK contacts excluded");
                row.put("minimumUpright",minimum[0]);row.put("restoredWhileActive",restored[0]);row.put("walkDisplacementAfterCancel",displacement);
                row.put("skillInferences",policy.ballSkillPolicySteps());row.put("trace",trace);
                var directory=Path.of(System.getProperty("mujobots.officialFootballEvidenceDir","build/reports/official-football"));
                Files.createDirectories(directory);Files.writeString(directory.resolve("k1-"+action.name().toLowerCase(Locale.ROOT)+".json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(row)+"\n");
                done[0]=true;cleanup.run();
                context.assertTrue(skillImpulse[0]>.01&&peak[0]>(action==FootballAction.SHOOT?1:.3),"Native foot contact produces meaningful ball velocity");
                context.assertTrue(error[0]<35,"Ball travels along the requested world heading");
                context.assertTrue(minimum[0]>.85,"Skill and WALK handoff remain upright");
                context.assertTrue(restored[0]&&displacement>.25,"Active save/reload and native WALK after cancellation");
                context.complete();
            }catch(Exception failure){done[0]=true;cleanup.run();throw new IllegalStateException(failure);}
        });
    }
    private static void runT1(TestContext context,FootballAction action) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(720,0,0);
        var centre=new ChunkPos(origin);var chunks=new ArrayList<ChunkPos>();
        for(int x=centre.x-1;x<=centre.x+3;x++)for(int z=centre.z-1;z<=centre.z+3;z++) {
            var chunk=new ChunkPos(x,z);if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);chunks.add(chunk);}
        }
        for(int x=0;x<38;x++)for(int z=0;z<38;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(15,4,15));double heading=0;
        RobotEntity[] robot={RobotRegistry.spawnLive(world,"booster_t1",feet,-90,"official")};
        var ball=new FootballBallEntity(dev.mujobots.MujoBots.BALL,world);
        ball.setPosition(feet.add(action==FootballAction.KICK?.5:.24,FootballBallEntity.RADIUS,.1));world.spawnEntity(ball);ball.observeFeet(robot[0]);
        double[] peak={0},minimum={1};long[] started={-1},walkAt={-1};boolean[] done={false},restored={false},placed={false};
        Vec3d[] walkStart={null};double[] contactImpulse={0},previousFootImpulse={0};long[] inferences={0};
        var trace=new ArrayList<Map<String,Object>>();
        var listener=PhysicsWorld.addStepListener((w,physics,step,time)->{
            if(w!=world||done[0]||robot[0].physicsSteps()==0)return;
            if((action==FootballAction.PASS||action==FootballAction.FANCY_FORWARD_KICK)&&!placed[0]&&robot[0].physicsSteps()>=1000){
                double[] root=physics.state(robot[0].model().qualified(robot[0].rootBody())),b=physics.state(ball.bodyName());
                double yaw=Math.atan2(2*(root[3]*root[6]+root[4]*root[5]),1-2*(root[5]*root[5]+root[6]*root[6]));
                double distance=action==FootballAction.PASS?.28:.30;
                b[0]=root[0]+distance*Math.cos(yaw)-.1*Math.sin(yaw);b[1]=root[1]+distance*Math.sin(yaw)+.1*Math.cos(yaw);
                Arrays.fill(b,7,13,0);physics.setState(ball.bodyName(),b);placed[0]=true;
            }
            if(started[0]<0)return;
            minimum[0]=Math.min(minimum[0],robot[0].uprightCosine());ball.sampleFootContacts(physics);
            if(walkAt[0]<0&&robot[0].ballSkillActive()){
                double[] state=physics.state(ball.bodyName());peak[0]=Math.max(peak[0],Math.hypot(state[7],state[8]));
                contactImpulse[0]+=Math.max(0,ball.footImpulse()-previousFootImpulse[0]);
            }
            previousFootImpulse[0]=ball.footImpulse();
            if(step%100==0&&walkAt[0]<0) {
                var state=robot[0].controller().ballSkill().save();
                trace.add(Map.of("step",robot[0].physicsSteps()-started[0],"upright",robot[0].uprightCosine(),
                    "mode",robot[0].controller().ballSkill().modeLabel(),"active",robot[0].ballSkillActive(),
                    "index",state.getInt("index"),"root",physics.state(robot[0].model().qualified(robot[0].rootBody())),
                    "action",robot[0].controller().ballSkill().lastAction()));
            }
        });
        Runnable cleanup=()->{robot[0].discard();ball.discard();try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
            chunks.forEach(c->world.setChunkForced(c.x,c.z,false));};
        context.runAtEveryTick(()->{
            if(done[0])return;
            try {
                var policy=(PolicyController)robot[0].controller();
                if(robot[0].physicsSteps()<1000)return;
                if(started[0]<0) {
                    if((action==FootballAction.PASS||action==FootballAction.FANCY_FORWARD_KICK)&&!placed[0])return;
                    context.assertTrue(policy.footballCapabilities().supports(action),"T1 official provider advertises action");
                    var selected=RobotMotionProfiles.select(robot[0].definition(),"official");
                    context.assertEquals(policy.footballCapabilities().supports(FootballAction.FANCY_FORWARD_KICK)?6L:policy.footballCapabilities().supports(FootballAction.GOALKEEP)?5L:policy.footballCapabilities().supports(FootballAction.KICK)?3L:2L,
                        FootballModels.candidates(selected).stream().filter(FootballModels.Candidate::runtimeEnabled).count(),
                        "T1 executable actors follow the selected contract");
                    context.assertTrue(policy.requestFootball(new FootballRequest(action,ball.getUuid(),heading,3,0)),
                        "T1 official model request accepted");
                    previousFootImpulse[0]=ball.footImpulse();started[0]=robot[0].physicsSteps();return;
                }
                if(!restored[0]&&robot[0].physicsSteps()-started[0]>=700) {
                    var old=robot[0];var saved=old.writeNbt(new NbtCompound());
                    var replacement=RobotRegistry.create(world,"booster_t1","official");replacement.readNbt(saved);
                    context.assertTrue(Arrays.equals(old.nativeSnapshot(),replacement.nativeSnapshot()),"T1 active native state reload");
                    old.discard();robot[0]=replacement;world.spawnEntity(replacement);ball.observeFeet(replacement);restored[0]=true;return;
                }
                if(walkAt[0]<0&&robot[0].physicsSteps()-started[0]>=(action==FootballAction.KICK?3400:2400)) {
                    inferences[0]=policy.ballSkillPolicySteps();
                    var directory=Path.of(System.getProperty("mujobots.officialFootballEvidenceDir","build/reports/official-football"));
                    Files.createDirectories(directory);Files.writeString(directory.resolve("t1-"+action.name().toLowerCase(Locale.ROOT)+"-trace.json"),
                        new GsonBuilder().setPrettyPrinting().create().toJson(trace)+"\n");
                    context.assertTrue(inferences[0]>0,"T1 temporal inference ran");
                    context.assertTrue(peak[0]>.25&&minimum[0]>.8&&contactImpulse[0]>.01,
                        "T1 native contact: speed="+peak[0]+", upright="+minimum[0]+", impulse="+contactImpulse[0]+", inferences="+inferences[0]);
                    if(action==FootballAction.PASS)context.assertTrue(peak[0]>.5&&peak[0]<2,
                        "Short pass has a measured lower-speed envelope: "+peak[0]);
                    policy.stopMotion();context.assertTrue(!policy.ballSkillActive(),"T1 cancellation returns WALK");
                    walkAt[0]=robot[0].physicsSteps();walkStart[0]=robot[0].getPos();policy.walk(.35,0,0);return;
                }
                if(walkAt[0]<0||robot[0].physicsSteps()-walkAt[0]<1500)return;
                double displacement=robot[0].getPos().subtract(walkStart[0]).horizontalLength();
                context.assertTrue(restored[0]&&displacement>.25&&minimum[0]>.8,"T1 reload and WALK handoff");
                var row=Map.of("action",action.name(),"peakPostContactBallSpeed",peak[0],"footImpulse",contactImpulse[0],
                    "minimumUpright",minimum[0],"restoredWhileActive",restored[0],"walkDisplacementAfterCancel",displacement,"skillInferences",inferences[0]);
                var directory=Path.of(System.getProperty("mujobots.officialFootballEvidenceDir","build/reports/official-football"));
                Files.createDirectories(directory);Files.writeString(directory.resolve("t1-"+action.name().toLowerCase(Locale.ROOT)+".json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(row)+"\n");
                done[0]=true;cleanup.run();context.complete();
            }catch(Exception failure){done[0]=true;cleanup.run();throw new IllegalStateException(failure);}
        });
    }
    private static void runGoalie(TestContext context,boolean left) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(800,0,0);
        var centre=new ChunkPos(origin);var chunks=new ArrayList<ChunkPos>();
        for(int x=centre.x-1;x<=centre.x+3;x++)for(int z=centre.z-1;z<=centre.z+3;z++){
            var chunk=new ChunkPos(x,z);if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);chunks.add(chunk);}
        }
        for(int x=0;x<38;x++)for(int z=0;z<38;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(15,4,15));
        RobotEntity[] robot={RobotRegistry.spawnLive(world,"booster_t1",feet,-90,"official")};
        var ball=new FootballBallEntity(dev.mujobots.MujoBots.BALL,world);
        ball.setPosition(feet.add(1.2,FootballBallEntity.RADIUS,left?-.3:.3));world.spawnEntity(ball);ball.observeFeet(robot[0]);
        long[] started={-1},walkAt={-1},inferences={0};boolean[] done={false},restored={false},launched={false},completed={false};
        double[] minUpright={1},minBallX={Double.POSITIVE_INFINITY},initialBallX={0},impulse={0};
        Vec3d[] walkStart={null};var trace=new ArrayList<Map<String,Object>>();
        var listener=PhysicsWorld.addStepListener((w,physics,step,time)->{
            if(w!=world||done[0]||started[0]<0||robot[0].physicsSteps()==0)return;
            if(!launched[0]){
                double[] state=physics.state(ball.bodyName());initialBallX[0]=state[0];state[7]=-3;physics.setState(ball.bodyName(),state);launched[0]=true;
            }
            minUpright[0]=Math.min(minUpright[0],robot[0].uprightCosine());
            if(walkAt[0]<0){
                double[] b=physics.state(ball.bodyName());minBallX[0]=Math.min(minBallX[0],b[0]);
                if(robot[0].ballSkillActive())for(String body:List.of("left_hip_yaw_link","right_hip_yaw_link","left_knee_pitch_link","right_knee_pitch_link",
                    "left_ankle_pitch_link","right_ankle_pitch_link","left_ankle_roll_link","right_ankle_roll_link")){
                    double[] force=physics.contactWrenchBetween(ball.bodyName(),robot[0].model().qualified(body));
                    impulse[0]+=Math.sqrt(force[0]*force[0]+force[1]*force[1]+force[2]*force[2])*physics.timestep();
                }
                if(step%100==0)trace.add(Map.of("step",robot[0].physicsSteps()-started[0],"upright",robot[0].uprightCosine(),
                    "root",physics.state(robot[0].model().qualified(robot[0].rootBody())),"ball",b,
                    "active",robot[0].ballSkillActive(),"state",robot[0].controller().ballSkill().save().getDouble("phase")));
            }
        });
        Runnable cleanup=()->{robot[0].discard();ball.discard();try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
            chunks.forEach(c->world.setChunkForced(c.x,c.z,false));};
        context.runAtEveryTick(()->{
            if(done[0])return;
            try{
                var policy=(PolicyController)robot[0].controller();if(robot[0].physicsSteps()<1000)return;
                if(started[0]<0){
                    context.assertTrue(policy.footballCapabilities().supports(FootballAction.GOALKEEP),"T1 official goalkeeper advertised");
                    context.assertTrue(policy.requestFootball(new FootballRequest(FootballAction.GOALKEEP,ball.getUuid(),0,0,0)),"T1 goalkeeper admitted");
                    started[0]=robot[0].physicsSteps();return;
                }
                if(!restored[0]&&robot[0].physicsSteps()-started[0]>=150){
                    var old=robot[0];var saved=old.writeNbt(new NbtCompound());var replacement=RobotRegistry.create(world,"booster_t1","official");
                    replacement.readNbt(saved);
                    context.assertTrue(Arrays.equals(old.nativeSnapshot(),replacement.nativeSnapshot()),"Goalie reload preserves native state");
                    context.assertTrue(old.controller().ballSkill().save().equals(replacement.controller().ballSkill().save()),"Goalie reload preserves dense history and phase");
                    old.discard();robot[0]=replacement;world.spawnEntity(replacement);ball.observeFeet(replacement);restored[0]=true;return;
                }
                if(walkAt[0]<0&&robot[0].physicsSteps()-started[0]>=1100){
                    inferences[0]=policy.ballSkillPolicySteps();completed[0]=!policy.ballSkillActive();
                    walkAt[0]=robot[0].physicsSteps();walkStart[0]=robot[0].getPos();policy.walk(.4,0,0);return;
                }
                if(walkAt[0]<0||robot[0].physicsSteps()-walkAt[0]<2000)return;
                double displacement=robot[0].getPos().subtract(walkStart[0]).horizontalLength();
                var row=new LinkedHashMap<String,Object>();row.put("side",left?"left":"right");
                row.put("incomingSpeed",3);row.put("minimumBallXFromInitial",minBallX[0]-initialBallX[0]);
                row.put("robotContactImpulse",impulse[0]);row.put("minimumUpright",minUpright[0]);
                row.put("restoredWhileActive",restored[0]);row.put("completedNaturally",completed[0]);
                row.put("skillInferences",inferences[0]);row.put("walkDisplacement",displacement);row.put("trace",trace);
                var directory=Path.of(System.getProperty("mujobots.officialFootballEvidenceDir","build/reports/official-football"));
                Files.createDirectories(directory);Files.writeString(directory.resolve("t1-goalie-"+(left?"left":"right")+".json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(row)+"\n");
                done[0]=true;cleanup.run();
                context.assertTrue(impulse[0]>.05&&minBallX[0]-initialBallX[0]>-1.5,"Actual incoming ball blocked before goal line");
                context.assertTrue(minUpright[0]>.8,"Crouch, recovery and WALK remain upright: "+minUpright[0]);
                context.assertTrue(completed[0]&&restored[0]&&inferences[0]==80,"Finite goalie completes after active restore");
                context.assertTrue(displacement>.15,"WALK after goalkeeper recovery: "+displacement);
                context.complete();
            }catch(Exception failure){done[0]=true;cleanup.run();throw new IllegalStateException(failure);}
        });
    }
}
