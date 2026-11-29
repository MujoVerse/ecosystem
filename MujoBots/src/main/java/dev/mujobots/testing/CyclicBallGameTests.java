package dev.mujobots.testing;

import com.google.gson.GsonBuilder;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.PolicyController;
import dev.mujobots.entity.*;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.nio.file.*;
import java.util.*;

/** Repeated semantic approach/SHOOT tasks, measured only through native contact. */
public final class CyclicBallGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=4000,batchId="cyclic_kick_k1",pack="booster_k1",shooting=true)
    public void k1ApproachAndKick(TestContext context){run(context,"booster_k1");}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=4000,batchId="cyclic_kick_t1",pack="booster_t1",shooting=true)
    public void t1ApproachAndKick(TestContext context){run(context,"booster_t1");}

    private void run(TestContext context,String id) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(288,0,0);
        var chunks=new ArrayList<ChunkPos>();var centre=new ChunkPos(origin.add(10,4,10));
        for(int x=centre.x-1;x<=centre.x+2;x++)for(int z=centre.z-1;z<=centre.z+2;z++) {
            var chunk=new ChunkPos(x,z);if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);chunks.add(chunk);}
        }
        for(int x=0;x<36;x++)for(int z=0;z<24;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(6,4,10));
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        RobotEntity[] robot={null};FootballBallEntity[] ball={null};
        double[] minimum={1},peak={0},error={Double.NaN};long[] shootRequests={0};boolean[] contact={false},done={false};
        List<Map<String,Object>> trials=new ArrayList<>();
        Runnable spawn=()->{
            minimum[0]=1;peak[0]=0;error[0]=Double.NaN;shootRequests[0]=0;contact[0]=false;
            robot[0]=RobotRegistry.spawnLive(world,id,feet,-90);
            ball[0]=new FootballBallEntity(dev.mujobots.MujoBots.BALL,world);
            double offset=-.12+.02666666666666667*trials.size();
            ball[0].setPosition(feet.add(2.1,FootballBallEntity.RADIUS,-offset));world.spawnEntity(ball[0]);ball[0].observeFeet(robot[0]);
            context.assertTrue(robot[0].capabilities().shooting(),"Pack advertises a ball skill");
            context.assertTrue(robot[0].claimControl(new RobotControlSource(){
                @Override public void beforeStep(RobotControlContext control){
                    if(control.observation().physicsSteps()<1000){control.walk(0,0,0);return;}
                    control.shoot(ball[0].getUuid(),0,3.4);shootRequests[0]++;
                }
            }),"Semantic source owns the robot");
        };
        var listener=PhysicsWorld.addStepListener((w,physics,step,time)->{
            // Cleanup discards the ball before the listener closes; a step in between must not sample it.
            if(w!=world||robot[0]==null||robot[0].isRemoved()||robot[0].physicsSteps()==0||ball[0]==null||ball[0].isRemoved())return;
            double[] root=physics.state(robot[0].model().qualified(robot[0].rootBody()));
            minimum[0]=Math.min(minimum[0],1-2*(root[4]*root[4]+root[5]*root[5]));
            ball[0].sampleFootContacts(physics);contact[0]|=ball[0].firstFootContactTime()>=0;
            if(contact[0]){
                double[] state=physics.state(ball[0].bodyName());double speed=Math.hypot(state[7],state[8]);
                if(speed>peak[0]){peak[0]=speed;error[0]=Math.toDegrees(Math.abs(Math.atan2(state[8],state[7])));}
            }
        });
        Runnable cleanup=()->{
            if(robot[0]!=null)robot[0].discard();if(ball[0]!=null)ball[0].discard();
            try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
            for(var chunk:chunks)world.setChunkForced(chunk.x,chunk.z,false);
        };
        try{spawn.run();}catch(RuntimeException failure){done[0]=true;cleanup.run();throw failure;}
        context.runAtEveryTick(()->{
            if(done[0])return;
            try {
                if(robot[0].physicsSteps()<6500&&context.getTick()<3999)return;
                var policy=(PolicyController)robot[0].controller();var row=new LinkedHashMap<String,Object>();
                row.put("trial",trials.size()+1);row.put("native_steps",robot[0].physicsSteps());row.put("shoot_requests",shootRequests[0]);
                row.put("skill",policy.ballSkill().modeLabel());row.put("skill_inferences",policy.ballSkillPolicySteps());
                row.put("foot_contact",contact[0]);row.put("peak_post_contact_ball_speed",peak[0]);row.put("direction_error_degrees",Double.isFinite(error[0])?error[0]:null);
                row.put("minimum_upright",minimum[0]);row.put("foot_impulse",ball[0].footImpulse());
                row.put("success",contact[0]&&peak[0]>=1&&error[0]<=25&&minimum[0]>.9&&policy.ballSkillPolicySteps()>0);
                trials.add(row);robot[0].discard();ball[0].discard();
                var directory=Path.of(System.getProperty("mujobots.ballEvidenceDir","mujobots/ball-acceptance"));Files.createDirectories(directory);
                var report=new LinkedHashMap<String,Object>();report.put("robot",id);report.put("trials",trials);report.put("success_definition","physical foot contact, speed >=1 m/s, direction error <=25 degrees, minimum upright >0.9, installed skill inference");
                report.put("success_rate",trials.stream().filter(r->Boolean.TRUE.equals(r.get("success"))).count()/(double)trials.size());
                Files.writeString(directory.resolve(id+".json"),new GsonBuilder().setPrettyPrinting().create().toJson(report)+"\n");
                if(trials.size()<10&&context.getTick()<3999){spawn.run();return;}
                done[0]=true;cleanup.run();
                context.assertTrue(trials.size()>=10,"At least ten complete trials");
                context.assertTrue(trials.stream().allMatch(r->((Number)r.get("skill_inferences")).longValue()>0),"Every trial executes the installed skill");
                context.assertTrue(trials.stream().anyMatch(r->Boolean.TRUE.equals(r.get("success"))),"At least one successful physical kick; inspect complete trial distribution");
                context.complete();
            }catch(Exception failure){done[0]=true;cleanup.run();if(failure instanceof RuntimeException e)throw e;throw new IllegalStateException(failure);}
        });
    }
}
