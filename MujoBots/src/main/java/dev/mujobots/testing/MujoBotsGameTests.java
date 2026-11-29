package dev.mujobots.testing;

import dev.mujocraft.world.PhysicsWorld;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Real server terrain, native WALK and articulated/control persistence. */
public final class MujoBotsGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    @dev.mujobots.testing.RobotGameTest(templateName = "mujocraft:test_room", tickLimit = 250)
    public void t2WalksOnMinecraftTerrainAndRestores(TestContext context) {
        var world = context.getWorld();
        BlockPos origin = context.getAbsolutePos(BlockPos.ORIGIN);
        for (int x = 0; x < 16; x++) for (int z = 0; z < 8; z++) {
            world.setBlockState(origin.add(x,3,z), Blocks.STONE.getDefaultState());
        }
        Vec3d feet = Vec3d.ofBottomCenter(origin.add(3,4,3));
        RobotEntity robot = dev.mujobots.api.RobotRegistry.spawnLive(world,"t2", feet, -90);
        context.waitAndRun(50, () -> {
            context.assertTrue(robot.uprightCosine() > .8, "T2 must stand using its policy and actual stone contacts");
            robot.walk(.35,0,0);
        });
        context.waitAndRun(160, () -> {
            context.assertTrue(robot.getX() - feet.x > .6, "T2 must physically WALK forward; displacement="+(robot.getX()-feet.x));
            context.assertTrue(robot.uprightCosine() > .7, "Walking T2 must remain upright");
            context.assertTrue(Math.abs(robot.policySteps()*10-robot.physicsSteps()) < 10,
                "50 Hz policy must run across 25-step game tick boundaries");
            long before = robot.policySteps();
            NbtCompound saved = robot.writeNbt(new NbtCompound());
            RobotEntity restored = dev.mujobots.entity.RobotEntity.of(world, "t2");
            restored.readNbt(saved);
            context.assertTrue(restored.controllerState().equals(robot.controllerState()), "Controller histories and countdown must round-trip");
            context.assertTrue(java.util.Arrays.equals(restored.nativeSnapshot(),robot.nativeSnapshot()), "Named native robot state must round-trip");
            robot.discard();
            world.spawnEntity(restored);
            // Actual terrain edit triggers shared-scene rebuilding without resetting WALK.
            world.setBlockState(origin.add(1,4,1), Blocks.STONE.getDefaultState());
            context.waitAndRun(20, () -> {
                context.assertTrue(restored.policySteps() > before, "Restored controller must continue");
                context.assertTrue(restored.uprightCosine() > .65, "Reloaded articulated state must remain upright");
                MujoBots.LOGGER.info("MujoBots real GameTest passed: displacement={}, steps={}, {}",
                    restored.getX()-feet.x,restored.policySteps(),PhysicsWorld.get(world).status());
                restored.discard();
                context.complete();
            });
        });
    }
}
