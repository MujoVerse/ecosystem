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

/** Opt-in integration fixtures, not claims about unadapted vendor football weights. */
public final class MotionFootballGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=220,batchId="motion_profiles",pack="booster_k1,booster_t1",optIn="mujobots.motionAcceptance")
    public void profilesCoexistAndPersist(TestContext context) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(480,0,0);
        var chunks=ground(context,origin);
        var robots=new ArrayList<RobotEntity>();var initial=new HashMap<UUID,Vec3d>();
        for(String id:List.of("booster_k1","booster_t1"))for(String motion:List.of("official","bhuman")) {
            var feet=Vec3d.ofBottomCenter(origin.add(5+robots.size()*6,4,6));
            var robot=RobotRegistry.spawnLive(world,id,feet,-90,motion);robots.add(robot);
            context.assertTrue(robot.definition()==RobotRegistry.get(id),"Motion selection retains the one physical robot definition");
            context.assertTrue(robot.motionProfile().equals(motion),"Selected profile is not an alias robot");
            boolean officialFootball=id.equals("booster_k1")&&robot.definition().data().has("official_football");
            context.assertTrue(robot.capabilities().shooting()==(motion.equals("bhuman")||officialFootball),"Only bound executable providers enable football");
            var policy=(PolicyController)robot.controller();
            context.assertTrue(policy.spec().cyclic==motion.equals("bhuman"),"Distinct actual policy contracts");
        }
        boolean[] restored={false},done={false};
        context.runAtEveryTick(()->{
            if(done[0])return;
            try {
                if(robots.stream().anyMatch(r->r.physicsSteps()<1000))return;
                if(!restored[0]) {
                    for(int i=0;i<robots.size();i++) {
                        var old=robots.get(i);var saved=old.writeNbt(new NbtCompound());
                        var replacement=RobotRegistry.create(world,old.robotId(),old.motionProfile());replacement.readNbt(saved);
                        context.assertTrue(replacement.motionProfile().equals(old.motionProfile()),"Full entity save retains selected motion");
                        context.assertTrue(Arrays.equals(replacement.nativeSnapshot(),old.nativeSnapshot()),"Reload retains native body snapshot");
                        old.discard();robots.set(i,replacement);world.spawnEntity(replacement);
                        initial.put(replacement.getUuid(),replacement.getPos());
                        replacement.walk(replacement.motionProfile().equals("official")?.6:.35,0,0);
                    }
                    restored[0]=true;return;
                }
                if(robots.stream().anyMatch(r->r.physicsSteps()<2000))return;
                var rows=new ArrayList<Map<String,Object>>();
                for(var robot:robots) {
                    double displacement=robot.getPos().subtract(initial.get(robot.getUuid())).horizontalLength();
                    context.assertTrue(displacement>.25&&robot.uprightCosine()>.9,"Reloaded profile performs native WALK upright");
                    rows.add(Map.of("robot",robot.robotId(),"profile",robot.motionProfile(),"displacement",displacement,
                        "upright",robot.uprightCosine(),"nativeSteps",robot.physicsSteps(),"entityReloaded",true));
                }
                write("profiles.json",rows);done[0]=true;
                robots.forEach(RobotEntity::discard);chunks.forEach(c->world.setChunkForced(c.x,c.z,false));context.complete();
            }catch(Exception error){done[0]=true;robots.forEach(RobotEntity::discard);chunks.forEach(c->world.setChunkForced(c.x,c.z,false));throw new IllegalStateException(error);}
        });
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=160,batchId="football_interface",pack="booster_k1",optIn="mujobots.motionAcceptance")
    public void externalProviderExecutesOnOfficialTermsAndHandsBack(TestContext context) {
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN).add(560,0,0);var chunks=ground(context,origin);
        var entity=RobotEntity.of(world,"booster_k1");
        var definition=RobotMotionProfiles.select(entity.definition(),"official");
        var instances=new ArrayList<FixtureBallSkill>();
        var provider=new BallSkillProvider(){
            @Override public String robotId(){return definition.id();}
            @Override public String id(){return definition.string("football_provider","default");}
            @Override public BallSkill create(RobotDefinition ignored){
                var skill=new FixtureBallSkill(){@Override public boolean select(FootballAction action){return true;}};
                instances.add(skill);return skill;
            }
            @Override public FootballCapabilities capabilities(RobotDefinition ignored){
                return new FootballCapabilities(Map.of(
                    FootballAction.SHOOT,new FootballCapabilities.Speed(1,4),
                    FootballAction.KICK,new FootballCapabilities.Speed(1,4),
                    FootballAction.PASS,new FootballCapabilities.Speed(1,4),
                    FootballAction.GOALKEEP,new FootballCapabilities.Speed(0,0)));
            }
        };
        var policy=new PolicyController(entity,definition,new BallSkills(List.of(provider)));
        var fixture=instances.getFirst();
        policy.spawnAt(Vec3d.ofBottomCenter(origin.add(6,4,6)),-90);
        PhysicsWorld.get(world).register(policy);
        var ball=new FootballBallEntity(dev.mujobots.MujoBots.BALL,world);ball.setPosition(entity.getPos().add(.4,-policy.standingHeight()+FootballBallEntity.RADIUS,0));world.spawnEntity(ball);
        var actions=FootballAction.values();
        long[] began={-1},stageStarted={-1};int[] action={0};boolean[] stopped={false},done={false};
        Runnable cleanup=()->{PhysicsWorld.unregisterIfPresent(world,policy);ball.discard();chunks.forEach(c->world.setChunkForced(c.x,c.z,false));};
        context.runAtEveryTick(()->{
            if(done[0])return;
            try {
                if(policy.physicsSteps()<1000)return;
                if(began[0]<0) {
                    context.assertTrue(policy.requestFootball(new FootballRequest(actions[0],ball.getUuid(),0,9,2)),"Installed external provider is executable on official terms");
                    var plain=new PolicyController(entity,definition,new BallSkills(List.of()));
                    context.assertTrue(!plain.requestFootball(new FootballRequest(FootballAction.PASS,ball.getUuid(),0,2,0)),"Unimplemented PASS is rejected, not mapped to SHOOT");
                    began[0]=stageStarted[0]=policy.physicsSteps();return;
                }
                if(!stopped[0]&&policy.physicsSteps()-stageStarted[0]>=25) {
                    context.assertTrue(policy.ballSkillActive()&&fixture.policySteps()>0,"Actual native stepping calls external provider");
                    context.assertTrue(fixture.command()[4]==(actions[action[0]]==FootballAction.GOALKEEP?0:4)&&fixture.command()[5]==2,"Speed envelope and preferred foot reach the provider");
                    var state=new NbtCompound();policy.save(state);
                    context.assertTrue(state.getString("footballAction").equals(actions[action[0]].name()),"Exact typed football action is persisted");
                    var restored=new PolicyController(entity,definition,new BallSkills(List.of(provider)));restored.restore(state);
                    context.assertTrue(restored.ballSkillActive(),"Provider action survives controller restoration");
                    action[0]++;
                    if(action[0]<actions.length) {
                        context.assertTrue(policy.requestFootball(new FootballRequest(actions[action[0]],ball.getUuid(),0,9,2)),"Next typed action is routed to the provider");
                        stageStarted[0]=policy.physicsSteps();return;
                    }
                    policy.stopMotion();
                    context.assertTrue(!policy.ballSkillActive()&&fixture.stopped(),"Cancel stops the provider and hands off targets");
                    policy.walk(.6,0,0);stopped[0]=true;return;
                }
                if(stopped[0]&&policy.physicsSteps()-stageStarted[0]>=100) {
                    context.assertTrue(policy.policySteps()>fixture.policySteps()&&policy.recoveryStatus().state()!=RobotRecoveryStatus.State.FAILED,"WALK inference resumes after provider handoff");
                    write("football-interface.json",Map.of("provider","test-fixture-only","officialWeightsExecuted",false,
                        "externalInferences",fixture.policySteps(),"foot",2,"speedClampedTo",4,"cancelled",true,"walkResumed",true));
                    write("football-actions.json",Arrays.stream(actions).map(Enum::name).toList());
                    done[0]=true;cleanup.run();context.complete();
                }
            }catch(Exception error){done[0]=true;cleanup.run();throw new IllegalStateException(error);}
        });
    }
    private static List<ChunkPos> ground(TestContext context,BlockPos origin) {
        var world=context.getWorld();var chunks=new ArrayList<ChunkPos>();var centre=new ChunkPos(origin);
        for(int x=centre.x-1;x<=centre.x+3;x++)for(int z=centre.z-1;z<=centre.z+2;z++){
            var chunk=new ChunkPos(x,z);if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);chunks.add(chunk);}
        }
        for(int x=0;x<38;x++)for(int z=0;z<20;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        return chunks;
    }
    private static void write(String file,Object value)throws java.io.IOException {
        var root=Path.of(System.getProperty("mujobots.motionEvidenceDir","build/reports/motion-football"));Files.createDirectories(root);
        Files.writeString(root.resolve(file),new GsonBuilder().setPrettyPrinting().create().toJson(value)+"\n");
    }
}
