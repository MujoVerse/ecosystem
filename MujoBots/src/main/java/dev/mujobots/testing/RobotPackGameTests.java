package dev.mujobots.testing;

import dev.mujobots.MujoBots;
import dev.mujobots.pack.RobotPacks;
import dev.mujobots.entity.*;
import dev.mujobots.exhibit.*;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.api.BallSkill;
import dev.mujobots.api.BallSkills;
import dev.mujobots.api.RobotControlSource;
import dev.mujobots.api.RobotControlContext;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.*;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import net.minecraft.block.Blocks;
import java.nio.file.*;
import java.util.*;

/** Three independent game boots exercise installed -> absent/save -> reinstalled. */
public final class RobotPackGameTests implements FabricGameTest {
    @GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="mujobots_pack_catalogue")
    public void exhibitsBorrowInstalledVisualsOrKeepStandaloneMeshes(TestContext context) {
        for(var entry:Map.of("booster_t2","t2","booster_k1_exhibit","booster_k1","booster_t1_exhibit","booster_t1").entrySet()) {
            var exhibit=ExhibitLibrary.robot(entry.getKey());
            context.assertTrue(!RobotPacks.exhibits().contains(entry.getKey())||exhibit!=null,"Installed exhibit loaded: "+entry.getKey());
            if(exhibit==null)continue;
            boolean installed=RobotPacks.hasRobot(entry.getValue());
            context.assertTrue((exhibit.visualSource()!=null)==installed,"Visual resolution follows installed live pack: "+entry);
            if(installed)context.assertTrue(exhibit.visualSource()==dev.mujobots.api.RobotRegistry.get(entry.getValue()),"Uses the live visual definition");
            else context.assertTrue(!exhibit.meshes().isEmpty(),"Standalone exhibit retains its own geometry");
            for(var clip:exhibit.clips().values())for(float[] frame:clip.frames())
                context.assertTrue(frame.length==3+7*exhibit.bodies().size(),"Every clip frame contains every pose channel");
            MujoBots.LOGGER.info("Exhibit visual {} -> {}; bodies={}, clips={}",exhibit.id(),
                installed?exhibit.visualSource().id():"own meshes",exhibit.bodies().size(),exhibit.clips().size());
        }
        context.complete();
    }
    @CustomTestProvider public Collection<TestFunction> ballSkillTests() { return PackGameTests.installed(this); }

    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=180,batchId="mujobots_ball_skill",shooting=true)
    public void ballSkillRunsThroughSemanticControlAndRestores(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<16;x++)for(int z=0;z<8;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(3,4,3));
        RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        FootballBallEntity ball=new FootballBallEntity(MujoBots.BALL,world);
        ball.setPosition(feet.add(3,FootballBallEntity.RADIUS,0));world.spawnEntity(ball);
        context.assertTrue(robot.claimControl(new RobotControlSource() {
            @Override public void beforeStep(RobotControlContext control) {
                if(robot.physicsSteps()>=500)control.shoot(ball.getUuid(),0,3);
            }
        }),"Semantic source claims the robot");
        boolean[] finished={false};
        context.runAtEveryTick(()->{
            if(finished[0]||robot.ballSkillPolicySteps()<10)return;
            finished[0]=true;
            try {
                context.assertTrue(robot.ballSkillActive(),"Semantic action activates the installed skill");
                context.assertTrue(robot.recordingPolicy().equals(robot.ballSkill().modeLabel()),"Telemetry label comes from the skill");
                context.assertTrue(robot.lastPolicyAction().length==robot.recordingLayout().joints().length,"Actions use model joint order");
                context.assertTrue(Arrays.stream(robot.lastPolicyAction()).allMatch(Double::isFinite),"Finite provider action");
                NbtCompound saved=robot.writeNbt(new NbtCompound());
                RobotEntity restored=dev.mujobots.entity.RobotEntity.of(world, "t2");
                // Autonomous saved actions resume; transient external ownership still stops on load.
                saved.putBoolean("externalControlled",false);restored.readNbt(saved);
                context.assertTrue(restored.ballSkillActive()&&restored.ballSkill().save().equals(robot.ballSkill().save()),"Opaque skill state and active mode round-trip");
                context.assertTrue(restored.policySteps()==robot.policySteps(),"Inference telemetry survives restoration");
                saved.putBoolean("externalControlled",true);
                RobotEntity released=dev.mujobots.entity.RobotEntity.of(world, "t2");released.readNbt(saved);
                context.assertTrue(!released.ballSkillActive(),"Restoring transient external ownership stops the action");
                int phase=robot.ballSkill().countdown();double[] targets=robot.ballSkill().targets();
                robot.releaseControl("Ball skill fixture completed");
                context.assertTrue(!robot.ballSkillActive()&&robot.controller().handoff().controlCountdown()==phase
                    &&Arrays.equals(robot.controller().handoff().controlTargets(),targets),"Stop hands targets and control phase back to locomotion");
                MujoBots.LOGGER.info("Ball skill GameTest passed: nativeSteps={}, policySteps={}, label={}",
                    robot.physicsSteps(),robot.ballSkillPolicySteps(),robot.ballSkill().modeLabel());
                context.complete();
            } finally {robot.discard();ball.discard();}
        });
    }

    @GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="mujobots_pack_catalogue")
    public void catalogueAndMissingSpawnAdmission(TestContext context) {
        context.assertTrue(ExhibitLibrary.robots().keySet().equals(RobotPacks.exhibits()),"Catalogue is the union of installed manifests");
        context.assertTrue(!ExhibitContent.EXHIBIT.isSummonable(),"Exhibit spawning validates catalogue ids before creating an entity");
        if(RobotPacks.hasRobot("t2")) {
            RobotEntity robot=dev.mujobots.entity.RobotEntity.of(context.getWorld(), "t2");
            boolean expected=BallSkills.installed().provider("t2").isPresent();
            context.assertTrue(robot.capabilities().shooting()==expected,"Shooting capability reflects the installed ball skill provider");
            robot.startBallSkill();
            context.assertTrue(robot.ballSkillActive()==expected,"A provided ball skill initializes and accepts the action");
            MujoBots.LOGGER.info("Installed T2 capability shooting={}; action active={}",robot.capabilities().shooting(),robot.ballSkillActive());
            robot.stopBallSkill();
            if(!expected) {
                NbtCompound saved=robot.writeNbt(new NbtCompound()),opaque=new NbtCompound();
                opaque.putString("fixture","opaque state retained without a provider");saved.put("shootController",opaque);
                robot.readNbt(saved);
                context.assertTrue(robot.writeNbt(new NbtCompound()).getCompound("shootController").equals(opaque),
                    "Absent providers do not discard saved opaque state");
            }
        }
        if(System.getProperty("mujobots.packPersistencePhase","").isEmpty()) {
            var manual=PackGameTests.installed(new ManualProviderFixture());
            context.assertTrue(manual.size()==1&&manual.iterator().next().manualOnly(),"Pack provider preserves isolated manual-only fixtures");
            var shooting=PackGameTests.installed(new BallTaskTests());
            context.assertTrue(shooting.size()==(PackGameTests.offersShooting()?1:0),"Shooting-dependent tests follow the installed capability");
            var robot=PackGameTests.installed(new RobotProviderFixture());
            context.assertTrue(robot.size()==(dev.mujobots.testing.PackGameTests.offersShooting("t2")?1:0),"A robot's tests require that robot's shooting capability");
            var fixtures=new BallSkills(List.of(new FixtureBallSkill.Provider("fixture_robot")));
            var definition=new dev.mujobots.api.RobotDefinition("fixture_robot","fixture:kind","fixture","robots/fixture_robot/",new com.google.gson.JsonObject());
            BallSkill skill=fixtures.provider("fixture_robot").orElseThrow().create(definition);
            skill.begin(new BallSkill.Handoff(3,new double[]{.1,.2}));
            skill.command(.3,-.1,true,.4,2,0);
            context.assertTrue(skill.substep(new double[2],new double[2],new double[]{1,0,0,0},new double[3]).length==2,
                "Fixture uses the robot's joint order");
            var checkpoint=skill.save();
            BallSkill restored=fixtures.provider("fixture_robot").orElseThrow().create(definition);restored.restore(checkpoint);
            context.assertTrue(restored.save().equals(checkpoint)&&restored.policySteps()==1,"Provider state round-trips opaquely");
            restored.stop();
            context.assertTrue(((FixtureBallSkill)restored).stopped()&&restored.countdown()==3,"Stop preserves handoff phase");
            context.assertTrue(fixtures.provider("t2").isEmpty(),"A fixture provider cannot enable another robot");
        }
        if(!RobotPacks.hasRobot("t2")) {
            RobotEntity missing=dev.mujobots.entity.RobotEntity.of(context.getWorld(), "t2");
            context.assertTrue(!missing.packAvailable(),"Missing T2 constructs safely without assets");
            context.assertTrue(!MujoBots.ROBOT.isSummonable(),"Vanilla summon cannot bypass missing-pack admission");
            boolean refused=false;try{dev.mujobots.api.RobotRegistry.spawnLive(context.getWorld(),"t2",Vec3d.ZERO,0);}catch(IllegalArgumentException expected){refused=true;}
            context.assertTrue(refused,"T2 cannot spawn without its pack");
        }
        if(!RobotPacks.hasRobot("g1")) {
            RobotEntity missing=dev.mujobots.entity.RobotEntity.of(context.getWorld(), "g1");
            context.assertTrue(!missing.packAvailable(),"Missing G1 constructs without ONNX linkage");
            context.assertTrue(!MujoBots.ROBOT.isSummonable(),"Vanilla summon cannot spawn missing G1");
            context.assertTrue(dev.mujobots.api.RobotRegistry.missingMessage("g1").getString().contains("g1"),"Missing pack has a useful message");
        }
        context.complete();
    }
    public static final class ManualProviderFixture {
        @RobotGameTest(templateName="mujocraft:test_room",tickLimit=40,pack="",manualOnly=true)
        public void isolated(TestContext context) { throw new AssertionError("Manual provider metadata fixture must not execute"); }
    }
    public static final class BallTaskTests {
        @RobotGameTest(templateName="mujocraft:test_room",tickLimit=40,pack="",shooting=true)
        public void isolated(TestContext context) { throw new AssertionError("Shooting provider metadata fixture must not execute"); }
    }
    public static final class RobotProviderFixture {
        @RobotGameTest(templateName="mujocraft:test_room",tickLimit=40,shooting=true)
        public void isolated(TestContext context) { throw new AssertionError("Robot provider metadata fixture must not execute"); }
    }
    @CustomTestProvider public Collection<TestFunction> persistencePhase() {
        RobotPacks.discover();String phase=System.getProperty("mujobots.packPersistencePhase","");
        if(!phase.isEmpty()&&!phase.equals("installed")) {
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((entity,world)->{
                for(String id:List.of("t2","g1","exhibit"))if(entity.getUuid().equals(read(id+"-installed").getUuid("UUID")))AT_LOAD.put(entity.getUuid(),stored(entity));
            });
        }
        return phase.isEmpty()?List.of():List.of(new TestFunction("mujobots_pack_persistence","robotpackgametests."+phase,"mujocraft:test_room",180,0L,true,c->persistence(c,phase)));
    }
    private Path file(String name) {
        return Path.of(System.getProperty("mujobots.packPersistenceDir")).resolve(name+".nbt");
    }
    private void write(String name,NbtCompound nbt) {
        try{Files.createDirectories(file(name).getParent());try(var stream=Files.newOutputStream(file(name))){NbtIo.writeCompressed(nbt,stream);}}
        catch(Exception error){throw new RuntimeException(error);}
    }
    private NbtCompound read(String name) {
        try(var stream=Files.newInputStream(file(name))){return NbtIo.readCompressed(stream,NbtSizeTracker.ofUnlimitedBytes());}
        catch(Exception error){throw new RuntimeException(error);}
    }
    private Entity entity(TestContext c,String id) {
        return switch(id){case "t2"->dev.mujobots.entity.RobotEntity.of(c.getWorld(), "t2");case "g1"->dev.mujobots.entity.RobotEntity.of(c.getWorld(), "g1");default->new ExhibitEntity(ExhibitContent.EXHIBIT,c.getWorld());};
    }
    private static NbtCompound stored(Entity e) {
        NbtCompound nbt=e.writeNbt(new NbtCompound());nbt.putString("id",net.minecraft.entity.EntityType.getId(e.getType()).toString());return nbt;
    }
    private static final Map<UUID,NbtCompound> AT_LOAD=new HashMap<>();
    private void persistence(TestContext c,String phase) {
        var world=c.getWorld();
        if(phase.equals("installed")) {
            c.assertTrue(RobotPacks.hasRobot("t2")&&RobotPacks.hasRobot("g1")&&!RobotPacks.exhibits().isEmpty(),"Initial phase needs all packs");
            BlockPos origin=c.getAbsolutePos(BlockPos.ORIGIN).add(32768,0,0);
            for(int x=0;x<20;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
            for(int x=-1;x<=2;x++)for(int z=-1;z<=1;z++){ChunkPos cp=new ChunkPos(origin);world.setChunkForced(cp.x+x,cp.z+z,true);}
            world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(origin);});
            RobotEntity t2=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",Vec3d.ofBottomCenter(origin.add(4,4,4)),-90);t2.appearance().appearance(0x3355aa,7);
            RobotEntity g1=dev.mujobots.api.RobotRegistry.spawnLive(world,"g1",Vec3d.ofBottomCenter(origin.add(10,4,4)),-90);
            ExhibitEntity exhibit=ExhibitContent.spawn(world,"unitree_go2","pose",Vec3d.ofBottomCenter(origin.add(15,4,4)),32,1.25f);exhibit.setPaused(true);
            Map<String,Entity> entities=Map.of("t2",t2,"g1",g1,"exhibit",exhibit);
            // Observe the exact final state that vanilla will write to the same world's region files.
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(server->{
                entities.forEach((id,e)->{write(id+"-installed",stored(e));MujoBots.LOGGER.info("Pack region-save installed {} UUID {}",id,e.getUuid());});
            });
            c.waitAndRun(70,()->{
                for(Entity e:List.of(t2,g1))c.assertTrue(((PhysicalRobot)e).physicsSteps()>0&&stored(e).getByteArray("native").length>0,"Installed robot produced actual native state");
                c.complete(); // Keep entities alive: vanilla saves them, never manually respawn them in later phases.
            });
        } else {
            c.assertTrue(phase.equals("missing")||phase.equals("reinstalled"),"Known persistence phase");
            if(phase.equals("missing"))c.assertTrue(RobotPacks.installed().isEmpty(),"Actual no-packs launch");
            for(String id:List.of("t2","g1","exhibit")) {
                NbtCompound saved=read(id+"-installed");NbtList pos=saved.getList("Pos",NbtElement.DOUBLE_TYPE);
                ChunkPos cp=new ChunkPos(BlockPos.ofFloored(pos.getDouble(0),pos.getDouble(1),pos.getDouble(2)));
                world.setChunkForced(cp.x,cp.z,true);
            }
            c.waitAndRun(40,()->{
                Map<String,Entity> entities=new LinkedHashMap<>();
                for(String id:List.of("t2","g1","exhibit")) {
                    NbtCompound before=read(id+"-installed");UUID uuid=before.getUuid("UUID");Entity e=world.getEntity(uuid);
                    c.assertTrue(e!=null,"Vanilla region storage reloaded the saved entity: "+id+" "+uuid);
                    NbtCompound atLoad=AT_LOAD.get(uuid);c.assertTrue(atLoad!=null,"Captured region-loaded state before first physics tick");
                    entities.put(id,e);
                    if(phase.equals("missing")) {
                        c.assertTrue(stored(e).equals(before),"All NBT preserved through missing-pack region load: "+id);
                        if(e instanceof PhysicalRobot robot)c.assertTrue(robot.physicsSteps()==0,"Placeholder runs no physics");
                    }else{
                        NbtCompound expected=before.copy(),loaded=atLoad.copy();
                        // elapsedTicks is derived from the running world clock, including while paused;
                        // the frozen display frame is pausedFrame and must remain exact.
                        if(e instanceof ExhibitEntity){expected.remove("elapsedTicks");loaded.remove("elapsedTicks");}
                        c.assertTrue(loaded.equals(expected),"Restored persisted state equals installed region-save state: "+id);
                        if(e instanceof PhysicalRobot robot)c.assertTrue(robot.physicsSteps()>before.getLong("physicsSteps"),"Reinstalled region-loaded robot resumes physics: "+id);
                        if(e instanceof RobotEntity t2&&t2.robotId().equals("t2"))c.assertTrue(t2.bodyColor()==0x3355aa&&t2.playerNumber()==7,"Saved appearance restored");
                        if(e instanceof ExhibitEntity exhibit)c.assertTrue(exhibit.robot()!=null&&exhibit.scale()==1.25f&&exhibit.paused(),"Saved exhibit playback restored");
                    }
                    MujoBots.LOGGER.info("Pack region-load {} {} UUID {}: passed",phase,id,uuid);
                }
                if(phase.equals("missing"))net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(server->entities.forEach((id,e)->write(id+"-missing",stored(e))));
                c.complete();
            });
        }
    }
}
