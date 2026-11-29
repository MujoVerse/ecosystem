package dev.mujobots.drone;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public final class DroneGameTests implements FabricGameTest {
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 175, batchId = "mujobots_drone")
    public void droneRestsOnBlocksHitsCeilingAndFallsAfterRawPulse(TestContext context) {
        var world = context.getWorld();
        var origin = context.getAbsolutePos(BlockPos.ORIGIN);
        for (int x = 1; x <= 7; x++) for (int z = 1; z <= 7; z++) {
            world.setBlockState(origin.add(x, 3, z), Blocks.STONE.getDefaultState());
            world.setBlockState(origin.add(x, 7, z), Blocks.STONE.getDefaultState());
        }
        var surface = Vec3d.ofBottomCenter(origin.add(4, 4, 4));
        var drone = DroneEntity.deploy(world, surface, 180);
        if (drone == null) { context.throwGameTestException("Drone could not be deployed"); return; }
        context.waitAndRun(18, () -> {
            context.assertTrue(Math.abs(drone.getY() - surface.y - DroneModel.SKID_DEPTH) < .03, "Skids must rest on native Minecraft floor");
            drone.flight().raw(new double[]{.8, .8, .8, .8}, 25 * 56);
        });
        context.waitAndRun(66, () -> {
            double height = drone.getY() - surface.y;
            context.assertTrue(height > 2.8 && height < 3.02 && Math.abs(drone.nativeState()[9]) < .20,
                "Ascending drone must actually hit the ceiling, y=" + height);
        });
        context.waitAndRun(143, () -> {
            context.assertTrue(drone.mode() == Quadrotor.Mode.OFF, "Raw experiment must not enter hover after it ends");
            context.assertTrue(Math.abs(drone.getY() - surface.y - DroneModel.SKID_DEPTH) < .05,
                "After motor spin-down the drone must land by contact");
            drone.discard();
            context.complete();
        });
    }
}
