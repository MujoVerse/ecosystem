package dev.mujobots.testing;

import com.google.gson.GsonBuilder;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.PolicyController;
import dev.mujobots.recording.RobotRecordings;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.nio.file.*;
import java.util.*;

/** Real stone terrain, native 2 ms metrics, A3 samples and inference-boundary dumps. */
public final class PolicyGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_a_k1_forward",pack="booster_k1")
    public void k1Forward(TestContext context){run(context,"booster_k1",0);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_a_k1_lateral",pack="booster_k1")
    public void k1Lateral(TestContext context){run(context,"booster_k1",1);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_a_k1_yaw",pack="booster_k1")
    public void k1Yaw(TestContext context){run(context,"booster_k1",2);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_c_t1_forward",pack="booster_t1")
    public void t1Forward(TestContext context){run(context,"booster_t1",0);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_c_t1_lateral",pack="booster_t1")
    public void t1Lateral(TestContext context){run(context,"booster_t1",1);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_c_t1_yaw",pack="booster_t1")
    public void t1Yaw(TestContext context){run(context,"booster_t1",2);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_b_go1_forward",pack="unitree_go1")
    public void go1Forward(TestContext context){run(context,"unitree_go1",0);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_b_go1_lateral",pack="unitree_go1")
    public void go1Lateral(TestContext context){run(context,"unitree_go1",1);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=430,batchId="policy_b_go1_yaw",pack="unitree_go1")
    public void go1Yaw(TestContext context){run(context,"unitree_go1",2);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=80,batchId="policy_throwing_skill",pack="booster_k1",shooting=true)
    public void throwingProviderCannotEscapeFailureShutdown(TestContext context)throws Exception {
        var robot=RobotRegistry.create(context.getWorld(),"booster_k1");
        var policy=(PolicyController)robot.controller();
        var delegate=new FixtureBallSkill();int[] stops={0},targets={0};boolean[] released={false};
        var provider=(BallSkill)java.lang.reflect.Proxy.newProxyInstance(BallSkill.class.getClassLoader(),new Class<?>[]{BallSkill.class},(proxy,method,args)->{
            if(method.getName().equals("stop")){stops[0]++;throw new IllegalStateException("fixture stop failure");}
            if(method.getName().equals("targets")){targets[0]++;throw new LinkageError("fixture targets failure");}
            try{return method.invoke(delegate,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
        });
        var field=PolicyController.class.getDeclaredField("externalSkill");field.setAccessible(true);field.set(policy,provider);
        context.assertTrue(policy.claimControl(new RobotControlSource(){public void beforeStep(RobotControlContext c){}public void released(String reason){released[0]=true;}}),"Fixture source claimed");
        policy.startBallSkill();
        // A native-read failure enters beforeStep's actual catch/fail path. Neither
        // provider shutdown failure may escape it or leave ownership latched.
        policy.beforeStep(null,0);
        context.assertTrue(stops[0]==1&&targets[0]==1,"Both throwing shutdown callbacks were contained once");
        context.assertTrue(released[0]&&policy.controlSource()==null&&!policy.ballSkillActive(),"Failure releases skill and owner");
        context.assertTrue(policy.recoveryStatus().state()==RobotRecoveryStatus.State.FAILED,"Original policy failure retained");
        policy.stopBallSkill();context.assertTrue(stops[0]==1,"Shutdown is idempotent after failure");context.complete();
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=80,batchId="policy_native_failure",pack="booster_k1")
    public void nativeFailureBelongsToWorldAndKeepsControllerOwnership(TestContext context) {
        var robot=RobotRegistry.create(context.getWorld(),"booster_k1");
        var policy=(PolicyController)robot.controller();policy.model();
        var source=new RobotControlSource(){public void beforeStep(RobotControlContext control){}};
        context.assertTrue(policy.claimControl(source),"Fixture source claimed");
        var backend=(dev.mujocraft.physics.PhysicsBackend)java.lang.reflect.Proxy.newProxyInstance(
            dev.mujocraft.physics.PhysicsBackend.class.getClassLoader(),new Class<?>[]{dev.mujocraft.physics.PhysicsBackend.class},
            (proxy,method,args)->{throw new dev.mujocraft.physics.NativePhysicsException("F10 native read failure");});
        try {policy.beforeStep(backend,0);throw new AssertionError("Native error must reach the world owner");}
        catch(dev.mujocraft.physics.NativePhysicsException expected){
            context.assertTrue("F10 native read failure".equals(expected.getMessage()),"Native message retained");
        }
        context.assertTrue(policy.controlSource()==source&&policy.recoveryStatus().state()!=RobotRecoveryStatus.State.FAILED,
            "Native failure must not release ownership, reset history or mark the policy failed");
        policy.releaseControl("fixture cleanup");robot.discard();context.complete();
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_ball_observation",pack="booster_k1",shooting=true)
    public void k1SemanticBallLookupMatchesNativeScene(TestContext context) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(192,0,0);
        var forced=new ArrayList<ChunkPos>();var centre=new ChunkPos(origin);
        for(int x=centre.x-1;x<=centre.x+1;x++)for(int z=centre.z-1;z<=centre.z+1;z++) {
            var chunk=new ChunkPos(x,z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);forced.add(chunk);}
        }
        for(int x=0;x<14;x++)for(int z=0;z<14;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(4,4,6));
        var ballPosition=feet.add(2,.3,.7);
        // As in the existing policy fixtures, wait for the forced native lane
        // to tick before the headless runner consumes its test tick budget.
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet))&&world.shouldTickEntity(BlockPos.ofFloored(ballPosition));});
        var robot=RobotRegistry.spawnLive(world,"booster_k1",feet,-90);
        var ball=new dev.mujobots.entity.FootballBallEntity(dev.mujobots.MujoBots.BALL,world);
        ball.setPosition(ballPosition);context.assertTrue(world.spawnEntity(ball),"Physical ball spawns in its tickable lane");
        BallObservation[] observed={null};long[] observedStep={-1},samples={0};String[] failure={null};
        var absent=UUID.randomUUID();
        context.assertTrue(robot.claimControl(new RobotControlSource(){
            @Override public void beforeStep(RobotControlContext control) {
                observed[0]=control.ball(ball.getUuid());observedStep[0]=control.observation().worldSubsteps();
                if(control.ball(absent)!=null||control.ball(robot.getUuid())!=null)failure[0]="Invalid target returned a ball";
                control.walk(0,0,0);
            }
        }),"K1 accepts the existing semantic control source");
        var listener=PhysicsWorld.addStepListener((w,physics,step,time)->{
            if(w!=world||observedStep[0]!=step||robot.physicsSteps()<50)return;
            var sample=observed[0];
            if(sample==null){failure[0]="K1 semantic context omitted the physical ball";return;}
            var state=physics.state(ball.bodyName());var anchor=PhysicsWorld.get(world).anchor();
            var p=dev.mujocraft.physics.Frames.toMinecraft(state[0],state[1],state[2]);
            var v=dev.mujocraft.physics.Frames.toMinecraft(state[7],state[8],state[9]);
            if(!sample.id().equals(ball.getUuid())||sample.position().distanceTo(new Vec3d(p[0]+anchor.x,p[1]+anchor.y,p[2]+anchor.z))>1e-8
                ||sample.velocity().distanceTo(new Vec3d(v[0],v[1],v[2]))>1e-8)failure[0]="Semantic ball UUID/position/velocity differs from native scene";
            samples[0]++;
        });
        context.runAtEveryTick(()->{
            if(robot.physicsSteps()<150&&context.getTick()<99)return;
            try {
                context.assertTrue(failure[0]==null,String.valueOf(failure[0]));
                context.assertTrue(samples[0]>=50,"At least 50 same-substep native ball observations; samples="+samples[0]+", nativeSteps="+robot.physicsSteps());
                context.assertTrue(robot.capabilities().shooting(),"K1 advertises its installed policy ball skill");
                context.complete();
            }finally{
                try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
                robot.discard();ball.discard();for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
            }
        });
    }
    private void run(TestContext context,String id,int axis) {
        var world=context.getWorld();
        BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN).add(96,0,0);
        var forced=new ArrayList<ChunkPos>();
        var centre=new ChunkPos(origin.add(12,4,12));
        for(int x=centre.x-1;x<=centre.x+2;x++)for(int z=centre.z-1;z<=centre.z+2;z++) {
            var chunk=new ChunkPos(x,z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);forced.add(chunk);}
        }
        for(int x=0;x<36;x++)for(int z=0;z<28;z++)
            world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(8,4,10));
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        var robot=RobotRegistry.create(world,id);robot.spawnAt(feet,-90);
        var policy=(PolicyController)robot.controller();
        List<PolicyController.Sample> samples=new ArrayList<>();
        policy.observeInferences(samples::add);
        world.spawnEntity(robot);
        long[] startStep={-1},endStep={-1};
        double[][] first={null},last={null};
        double[] minimum={1},previousYaw={Double.NaN},yawDelta={0};
        boolean[] walking={false},finished={false};
        var listener=PhysicsWorld.addStepListener((observedWorld,physics,step,time)->{
            if(observedWorld!=world||robot.physicsSteps()==0||robot.isRemoved())return;
            double[] root=physics.state(robot.model().qualified(robot.rootBody()));
            minimum[0]=Math.min(minimum[0],1-2*(root[4]*root[4]+root[5]*root[5]));
            if(!walking[0]||endStep[0]>=0)return;
            double yaw=Math.atan2(2*(root[3]*root[6]+root[4]*root[5]),1-2*(root[5]*root[5]+root[6]*root[6]));
            if(startStep[0]<0){startStep[0]=step;first[0]=root.clone();previousYaw[0]=yaw;}
            yawDelta[0]+=Math.atan2(Math.sin(yaw-previousYaw[0]),Math.cos(yaw-previousYaw[0]));previousYaw[0]=yaw;
            last[0]=root.clone();
            if(step-startStep[0]>=5000)endStep[0]=step;
        });
        Runnable cleanup=()->{
            RobotRecordings.flushSafely(robot,"robot_unload");policy.observeInferences(null);
            try{listener.close();}catch(Exception error){throw new IllegalStateException(error);}
            robot.discard();for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
        };
        context.runAtEveryTick(()->{
            if(finished[0])return;
            try {
                if(!walking[0]) {
                    if(robot.physicsSteps()<1000)return;
                    var source=world.getServer().getCommandSource().withWorld(world).withPosition(feet);
                    double value=id.equals("unitree_go1")?(axis==1?Math.min(.5,robot.capabilities().maximumLateral()*2/3):.5):
                        axis==0?robot.capabilities().maximumForward():axis==1?robot.capabilities().maximumLateral():robot.capabilities().maximumYawRate();
                    String command="mujobots walk "+robot.getUuidAsString()+" "+(axis==0?value:0)+" "+(axis==1?value:0)+" "+(axis==2?value:0);
                    context.assertTrue(world.getServer().getCommandManager().getDispatcher().execute(command,source)==1,"Real dispatcher WALK");
                    RobotRecordings.start(robot);walking[0]=true;
                }
                if(endStep[0]>=0) {
                    var recording=RobotRecordings.stop(robot,"command");
                    double seconds=(endStep[0]-startStep[0])*.002;
                    double forward=(last[0][0]-first[0][0])/seconds,lateral=(last[0][1]-first[0][1])/seconds,yaw=yawDelta[0]/seconds;
                    String label=List.of("forward","lateral","yaw").get(axis);
                    Path output=Path.of(System.getProperty("mujobots.policyEvidenceDir",
                        world.getServer().getSavePath(net.minecraft.util.WorldSavePath.ROOT).resolve("mujobots/policy-acceptance").toString())).resolve(id+"-"+label);
                    Files.createDirectories(output);
                    Files.copy(recording.path(),output.resolve("recording.npz"),StandardCopyOption.REPLACE_EXISTING);
                    Files.copy(RobotRecordings.metadataPath(recording.path()),output.resolve("recording.meta.json"),StandardCopyOption.REPLACE_EXISTING);
                    var gson=new GsonBuilder().setPrettyPrinting().create();
                    Files.writeString(output.resolve("states.json"),gson.toJson(Map.of("robot",id,"frames",samples))+"\n");
                    var metrics=new LinkedHashMap<String,Object>();
                    metrics.put("robot",id);metrics.put("axis",label);metrics.put("seconds",seconds);
                    metrics.put("mean_forward_speed",forward);metrics.put("mean_lateral_speed",lateral);
                    metrics.put("mean_yaw_rate",yaw);metrics.put("minimum_upright_cosine",minimum[0]);
                    double requested=id.equals("unitree_go1")?(axis==1?Math.min(.5,robot.capabilities().maximumLateral()*2/3):.5):
                        axis==0?robot.capabilities().maximumForward():axis==1?robot.capabilities().maximumLateral():robot.capabilities().maximumYawRate();
                    metrics.put("requested_speed",requested);
                    metrics.put("native_steps",endStep[0]-startStep[0]);metrics.put("frames",samples.size());metrics.put("a3_frames",recording.frames());
                    boolean passed=minimum[0]>.9&&(axis==0?Math.abs(forward-requested)<=requested*.25:axis==1?lateral>0:yaw>0);
                    metrics.put("passed",passed);Files.writeString(output.resolve("metrics.json"),gson.toJson(metrics)+"\n");
                    dev.mujobots.MujoBots.LOGGER.info("Policy acceptance {} {}: {}",id,label,metrics);
                    context.assertTrue(passed,"Policy speed/direction/upright acceptance: "+metrics);
                    context.assertTrue(samples.size()>=200&&recording.frames()>=200,"At least 200 matched recorded native states");
                    var saved=new net.minecraft.nbt.NbtCompound();policy.save(saved);
                    var restored=new PolicyController(robot,robot.definition());restored.restore(saved);
                    var again=new net.minecraft.nbt.NbtCompound();restored.save(again);
                    context.assertTrue(saved.equals(again),"Policy histories, commands, targets, cadence, native snapshot and counters restore exactly");
                    var differentGait=saved.copy();differentGait.getCompound("controller").putString("policyContract","another-gait-contract");
                    var switched=new PolicyController(robot,robot.definition());switched.restore(differentGait);
                    context.assertTrue(Arrays.equals(switched.walkCommand(),new double[3]),"Changing gait contract clears saved commands/history");
                    context.assertTrue(Arrays.equals(switched.nativeSnapshot(),policy.nativeSnapshot()),"Changing gait retains native physical snapshot");
                    finished[0]=true;cleanup.run();context.complete();
                } else if(context.getTick()>=429) {finished[0]=true;cleanup.run();}
            }catch(Exception failure) {
                finished[0]=true;cleanup.run();
                if(failure instanceof RuntimeException error)throw error;
                throw new IllegalStateException("Policy acceptance",failure);
            }
        });
    }
}
