package dev.mujocraft.testing;

import dev.mujocraft.MujoCraft;
import dev.mujocraft.entity.RagdollEntity;
import dev.mujocraft.entity.RagdollEntity.Link;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class RagdollGameTests implements FabricGameTest {
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 100, batchId = "mujocraft_ragdoll")
    public void ragdollFallsWithIndependentJointsAndStopsAtMinecraftFloor(TestContext context)
        throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var world = context.getWorld();
        BlockPos origin = context.getAbsolutePos(new BlockPos(4, 4, 4));
        for (int x = -3; x <= 6; x++) for (int z = -3; z <= 6; z++) {
            world.setBlockState(origin.add(x, -1, z), Blocks.STONE.getDefaultState());
            for (int y = 0; y < 3; y++) world.setBlockState(origin.add(x, y, z), Blocks.AIR.getDefaultState());
        }
        Vec3d feet = Vec3d.ofBottomCenter(origin);
        var source = world.getServer().getCommandSource().withWorld(world).withPosition(feet)
            .withRotation(Vec2f.ZERO).withSilent();
        world.getServer().getCommandManager().getDispatcher().execute(
            "mujocraft ragdoll " + feet.x + " " + feet.y + " " + feet.z, source);
        RagdollEntity doll = world.getEntitiesByType(MujoCraft.RAGDOLL, e -> e.getPos().isInRange(feet, 2)).stream()
            .findFirst().orElseThrow(() -> new IllegalStateException("Ragdoll command did not spawn the prop"));
        PhysicsWorld physics = PhysicsWorld.get(world);
        physics.prepareScene();
        var start = doll.getPos();
        var originalElbow = elbowAngle(doll);
        var forearm = doll.pose(Link.RIGHT_FOREARM, 1);
        doll.applyImpulse(new Vec3d(0, 0, -9), start.add(forearm.offset()).add(0, -.3, -.1));
        float[] peakElbow = {0};
        context.runAtEveryTick(() -> {
            if (!doll.isRemoved()) peakElbow[0] = Math.max(peakElbow[0], Math.abs(elbowAngle(doll) - originalElbow));
        });
        context.waitAndRun(15, () -> {
            context.assertTrue(peakElbow[0] > .08, "The forearm must bend relative to its upper arm: " + peakElbow[0]);
            var head = doll.pose(Link.HEAD, 1);
            doll.applyImpulse(new Vec3d(50, 0, 18), doll.getPos().add(head.offset()).add(-.23, .25, 0));
            context.waitAndRun(45, () -> {
                try {
                    context.assertTrue(doll.getPos().x > start.x + .12, "A strike must move the prop: " + doll.getPos());
                    double upright = doll.pose(Link.TORSO, 1).rotation().transform(new Vector3f(0, 1, 0)).y;
                    context.assertTrue(Math.abs(upright) < .4, "The torso must lie down, not slide upright: " + upright);
                    double lowest = doll.getBoundingBox().minY - feet.y;
                    context.assertTrue(lowest > -.08 && lowest < .12, "The limbs must stop at the block floor: " + lowest);
                } finally {
                    doll.discard();
                }
                context.complete();
            });
        });
    }

    private static float elbowAngle(RagdollEntity doll) {
        return new Quaternionf(doll.pose(Link.RIGHT_ARM, 1).rotation()).conjugate()
            .mul(doll.pose(Link.RIGHT_FOREARM, 1).rotation()).angle();
    }
}
