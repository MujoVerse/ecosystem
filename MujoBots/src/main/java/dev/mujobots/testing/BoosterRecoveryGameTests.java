package dev.mujobots.testing;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import dev.mujobots.entity.RobotEntity;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.nio.file.*;
import java.util.*;

/** Opt-in local-image acceptance on real stone, command/agent entry and entity reload. */
public final class BoosterRecoveryGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=500,batchId="booster_recovery_k1_down",pack="booster_k1",optIn="mujobots.boosterRecoveryAcceptance")
    public void k1FacedownCommand(TestContext c){run(c,"booster_k1","facedown",true);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=500,batchId="booster_recovery_k1_up",pack="booster_k1",optIn="mujobots.boosterRecoveryAcceptance")
    public void k1FaceupAgent(TestContext c){run(c,"booster_k1","faceup",false);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=500,batchId="booster_recovery_t1_down",pack="booster_t1",optIn="mujobots.boosterRecoveryAcceptance")
    public void t1FacedownAgent(TestContext c){run(c,"booster_t1","facedown",false);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=500,batchId="booster_recovery_t1_up",pack="booster_t1",optIn="mujobots.boosterRecoveryAcceptance")
    public void t1FaceupCommand(TestContext c){run(c,"booster_t1","faceup",true);}

    private void run(TestContext context,String id,String variant,boolean manual) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN).add(768,0,0);
        var feet=Vec3d.ofBottomCenter(origin.add(10,4,10));var forced=new ArrayList<ChunkPos>();
        var centre=new ChunkPos(BlockPos.ofFloored(feet));
        for(int x=centre.x-1;x<=centre.x+1;x++)for(int z=centre.z-1;z<=centre.z+1;z++)
            if(!world.getForcedChunks().contains(ChunkPos.toLong(x,z))){world.setChunkForced(x,z,true);forced.add(new ChunkPos(x,z));}
        for(int x=0;x<26;x++)for(int z=0;z<24;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        RobotEntity[] robot={RobotRegistry.create(world,id)};
        robot[0].spawnAt(feet,-90);context.assertTrue(robot[0].capabilities().recovery(),"Actual augmented pack must supply recovery");
        var pack=PolicyControllerKind.pack(robot[0].definition());var spec=pack.spec;
        var p=BoosterRecoveryPolicy.load(spec,name->{try(var in=pack.resource(name)){return in.readAllBytes();}catch(Exception e){throw new IllegalStateException(e);}});
        var v=p.profile.getAsJsonObject("variants").getAsJsonObject(variant);
        double[] g=PolicySpec.numbers(v.getAsJsonArray("grav").get(0),3);
        double norm=Math.sqrt(Arrays.stream(g).map(x->x*x).sum());for(int i=0;i<3;i++)g[i]/=norm;
        double[] quat={1-g[2],-g[1],g[0],0};norm=Math.sqrt(Arrays.stream(quat).map(x->x*x).sum());for(int i=0;i<4;i++)quat[i]/=norm;
        double[] initial=PolicySpec.numbers(v.getAsJsonArray("joint").get(0),p.n);
        var random=new Random(317);for(int i=0;i<initial.length;i++)initial[i]+=random.nextGaussian()*.005;
        boolean[] placed={false},requested={false},recovered={false},restored={false},finished={false};
        long[] placedStep={-1};double[] recoveredAt={-1},startX={0},startZ={0},minimum={1},distance={0};
        String[] failure={null};var trace=new JsonArray();
        var source=new RobotControlSource() {
            @Override public void beforeStep(RobotControlContext control) {
                var observation=control.observation();var status=observation.recovery();
                if(!placed[0])return;
                if(!requested[0]&&observation.worldSubsteps()-placedStep[0]>=250&&status.available()) {
                    if(manual)try {
                        int result=world.getServer().getCommandManager().getDispatcher().execute("mujobots getup "+robot[0].getUuidAsString(),
                            world.getServer().getCommandSource().withWorld(world).withPosition(feet));
                        if(result!=1)failure[0]="GETUP command rejected";
                    }catch(Exception e){failure[0]=e.toString();}
                    else control.recover();
                    requested[0]=true;
                }
                if(requested[0]&&!recovered[0]&&status.state()==RobotRecoveryStatus.State.READY) {
                    recovered[0]=true;recoveredAt[0]=observation.nativeTime();
                    startX[0]=observation.rootPosition().x;startZ[0]=observation.rootPosition().z;
                }
                control.walk(recovered[0]&&observation.nativeTime()-recoveredAt[0]>1?(spec.cyclic?.35:.6):status.ownsBody()?.7:0,0,0);
                if(status.ownsBody()&&(robot[0].ballSkillActive()||!Arrays.equals(robot[0].walkCommand(),new double[3])))
                    failure[0]="Recovery must exclude WALK and ball skill";
                if(recovered[0]&&observation.nativeTime()-recoveredAt[0]>1) {
                    minimum[0]=Math.min(minimum[0],observation.upright());
                    distance[0]=Math.hypot(observation.rootPosition().x-startX[0],observation.rootPosition().z-startZ[0]);
                }
            }
            @Override public void released(String reason) {
                if(!reason.equals("acceptance reload")&&!reason.equals("acceptance cleanup"))failure[0]="Unexpected control release: "+reason;
            }
        };
        context.assertTrue(robot[0].claimControl(source),"Semantic source claims robot");
        world.spawnEntity(robot[0]);
        var listener=PhysicsWorld.addStepListener((owner,physics,step,time)->{
            if(owner!=world||robot[0].isRemoved()||robot[0].physicsSteps()==0||placed[0])return;
            double[] state=physics.state(robot[0].model().qualified(spec.rootBody));
            state[2]+=v.getAsJsonArray("height").get(0).getAsJsonArray().get(0).getAsDouble()+.04-robot[0].standingHeight();
            System.arraycopy(quat,0,state,3,4);Arrays.fill(state,7,13,0);
            physics.setState(robot[0].model().qualified(spec.rootBody),state);
            physics.jointPositions(Arrays.stream(spec.joints).map(robot[0].model()::qualified).toArray(String[]::new),initial);
            placed[0]=true;placedStep[0]=step;
        });
        Runnable cleanup=()->{
            try{listener.close();}catch(Exception e){throw new IllegalStateException(e);}
            robot[0].releaseControl("acceptance cleanup");robot[0].discard();
            for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
        };
        context.runAtEveryTick(()->{
            if(finished[0])return;
            try {
                var status=robot[0].recoveryStatus();
                var sample=new JsonObject();sample.addProperty("tick",context.getTick());sample.addProperty("state",status.state().name());
                sample.addProperty("upright",robot[0].uprightCosine());sample.addProperty("policySteps",robot[0].policySteps());trace.add(sample);
                if(!restored[0]&&status.state()==RobotRecoveryStatus.State.RECOVERING) {
                    var saved=robot[0].writeNbt(new NbtCompound());
                    var replacement=RobotRegistry.create(world,id);replacement.readNbt(saved);
                    context.assertTrue(saved.getCompound("recovery").equals(replacement.writeNbt(new NbtCompound()).getCompound("recovery")),
                        "Complete entity reload preserves recovery profile, targets, previous action and cadence");
                    context.assertTrue(Arrays.equals(replacement.nativeSnapshot(),robot[0].nativeSnapshot()),"Complete named native snapshot retained");
                    robot[0].releaseControl("acceptance reload");robot[0].discard();robot[0]=replacement;world.spawnEntity(replacement);
                    context.assertTrue(replacement.claimControl(source),"Source can reclaim restored entity");restored[0]=true;
                }
                if(failure[0]!=null||context.getTick()>=499||recovered[0]&&robot[0].observation().nativeTime()-recoveredAt[0]>4) {
                    finished[0]=true;
                    var result=new JsonObject();result.addProperty("robot",id);result.addProperty("variant",variant);
                    result.addProperty("entry",manual?"command-getup":"semantic-agent-recover");result.addProperty("requested",requested[0]);
                    result.addProperty("recovered",recovered[0]);result.addProperty("entityReloadMidRecovery",restored[0]);
                    result.addProperty("minimumUprightAfterHandoff",minimum[0]);result.addProperty("walkDisplacement",distance[0]);
                    result.addProperty("recoveryPoseAssistanceWrites",0);
                    result.addProperty("fixtureAndPersistenceWritesExcluded",true);
                    result.addProperty("nativeSnapshotRestoredDuringEntityReload",restored[0]);result.addProperty("failure",failure[0]);
                    result.add("trace",trace);
                    Path output=Path.of(System.getProperty("mujobots.policyEvidenceDir","build/reports/booster-recovery"));
                    Files.createDirectories(output);Files.writeString(output.resolve(id+"-"+variant+"-gametest.json"),result.toString());
                    context.assertTrue(failure[0]==null,String.valueOf(failure[0]));
                    context.assertTrue(requested[0]&&recovered[0]&&restored[0],"Real GETUP, physical recovery and entity reload complete");
                    context.assertTrue(minimum[0]>.8&&distance[0]>.25,"Physical upright and WALK after handoff: "+minimum[0]+", "+distance[0]);
                    context.complete();cleanup.run();
                }
            }catch(Exception|AssertionError e){finished[0]=true;cleanup.run();throw e instanceof RuntimeException r?r:new RuntimeException(e);}
        });
    }
}
