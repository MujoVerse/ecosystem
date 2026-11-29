package dev.minearena.testing;

import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import dev.minearena.arena.ArenaScene;
import dev.minearena.football.FootballTask;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.server.world.ServerWorld;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Real map, real WALK/SHOOT, original ball resistance and a native 500 Hz goal referee. */
public final class FootballGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    private static final int TICK_LIMIT=2100;

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=TICK_LIMIT,optIn="minearena.footballGametest",batchId="minearena_football",pack="t2",shooting=true)
    public void cornerToMidfieldBallAndOppositeGoal(TestContext context) {
        BlockPos center=context.getAbsolutePos(BlockPos.ORIGIN).add(2048,0,0);
        ServerWorld world=context.getWorld();
        List<ChunkPos> required=new ArrayList<>(),forced=new ArrayList<>();
        RobotEntity robot;
        try {
            // FULL chunks can still have HIDDEN entity sections. Load the arena
            // before spawning either participant, including the terrain capture
            // margin, so they enter the same first native scene through ENTITY_LOAD.
            for(int x=Math.floorDiv(center.getX()+ArenaScene.MIN_X,16)-1;x<=Math.floorDiv(center.getX()+ArenaScene.MAX_X,16)+1;x++)
                for(int z=Math.floorDiv(center.getZ()+ArenaScene.MIN_Z,16)-1;z<=Math.floorDiv(center.getZ()+ArenaScene.MAX_Z,16)+1;z++) {
                    ChunkPos chunk=new ChunkPos(x,z);
                    required.add(chunk);
                    if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);forced.add(chunk);}
                }
            world.getServer().runTasks(()->{
                world.getChunkManager().executeQueuedTasks();
                for(ChunkPos chunk:required)if(!world.shouldTickEntity(chunk.getStartPos()))return false;
                return world.shouldTickEntity(center)&&world.shouldTickEntity(center.add(-11,0,-7));
            });
            robot=FootballTask.start(world,center,"t2");
        } catch(RuntimeException|Error failure) {
            for(ChunkPos chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
            throw failure;
        }
        var scene=dev.mujocraft.world.PhysicsWorld.get(world);
        MujoBots.LOGGER.info("Football fixture ready: tick={}, forcedChunks={}, center={}, sceneAnchor={}, sceneSubsteps={}, robotPhysicsSteps={}, shootAvailable={}",
            context.getTick(),forced.size(),center,scene.anchor(),scene.substeps(),robot.physicsSteps(),dev.mujobots.testing.PackGameTests.offersShooting("t2"));
        Runnable cleanup=()->{
            FootballTask task=FootballTask.get(robot);
            if(!task.finished())task.cancel(robot);
            if(world.getEntity(task.ballId())!=null)world.getEntity(task.ballId()).discard();
            robot.discard();
            for(ChunkPos chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
        };
        String[] previousState={""};
        int[] ticks={0};
        boolean[] finished={false};
        context.runAtEveryTick(() -> {
            if(finished[0])return;
            try {
                FootballTask task=FootballTask.get(robot);
                ticks[0]++;
                String state=task.state().name();
                if(!previousState[0].equals(state)||ticks[0]%100==0) {
                    MujoBots.LOGGER.info("Football task {} at {} s: robot=({}, {}, {}), upright={}",
                        state,task.elapsed(),robot.getX(),robot.getY(),robot.getZ(),robot.uprightCosine());
                    previousState[0]=state;
                }
                if(task.state()==FootballTask.State.FAILED||task.state()==FootballTask.State.CANCELLED) {
                    var receipt=task.receipt();
                    persistReceipt(receipt);
                    MujoBots.LOGGER.error("Football failed: {}",receipt);
                    context.throwGameTestException("Football "+receipt.get("failureReason").getAsString()+"; run="+receipt.get("runId").getAsString());
                }
                if(!task.goal()) {
                    // Preserve the original tick limit and its failure; release only
                    // this fixture's leases on the final poll before vanilla times out.
                    if(context.getTick()>=TICK_LIMIT-1){persistReceipt(task.receipt());finished[0]=true;cleanup.run();}
                    return;
                }
                var receipt=task.receipt();
                context.assertTrue(receipt.get("genuineFootContactAfterShoot").getAsBoolean(),"A goal requires measured foot-ball contact after SHOOT");
                context.assertTrue(receipt.get("robotPathMetres").getAsDouble()>10,"Robot must travel from the actual corner");
                context.assertTrue(receipt.getAsJsonObject("goalCrossing").get("afterGenuineShootFootContact").getAsBoolean(),"Whole-ball crossing must follow actual contact");
                RobotEntity restored=dev.mujobots.entity.RobotEntity.of(context.getWorld(), "t2");
                restored.readNbt(robot.writeNbt(new NbtCompound()));
                FootballTask restoredTask=FootballTask.restore(task.save());
                context.assertTrue(restoredTask.goal(),"Completed scenario state must survive activity serialization");
                context.assertTrue(restoredTask.ballId().equals(task.ballId()),"Associated ball identity must persist");
                persistReceipt(receipt);
                MujoBots.LOGGER.info("RoboCup actual corner-to-goal passed: {}",receipt);
                finished[0]=true;cleanup.run();
                context.complete();
            } catch(RuntimeException|Error failure) {
                finished[0]=true;cleanup.run();throw failure;
            }
        });
    }
    private static void persistReceipt(com.google.gson.JsonObject receipt) {
        try {Files.writeString(FabricLoader.getInstance().getGameDir().resolve("football-gametest.json"),receipt.toString());}
        catch(IOException failure){throw new IllegalStateException("Cannot persist football evidence",failure);}
    }
}
