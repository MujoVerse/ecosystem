package dev.minearena.testing;

import dev.minearena.MineArena;
import dev.minearena.MineArenaState;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.FootballBallEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

/** Standalone item acceptance, including installations without any robot packs. */
public final class FootballItemGameTests implements FabricGameTest {
    @GameTest(templateName="mujocraft:test_room", tickLimit=40, batchId="minearena_football_item")
    public void survivalPlacesOnlyOnePhysicalBallAndConsumesOneItem(TestContext context) {
        var world = context.getWorld();
        var block = context.getAbsolutePos(new BlockPos(4, 3, 4));
        world.setBlockState(block, Blocks.STONE.getDefaultState());
        world.setBlockState(block.up(), Blocks.AIR.getDefaultState());
        int robots = world.getEntitiesByType(MujoBots.ROBOT, e -> true).size();
        var match = MineArenaState.get(world).match;
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        var stack = new ItemStack(MineArena.FOOTBALL, 3);
        player.setStackInHand(Hand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3d.ofBottomCenter(block.up()), Direction.UP, block, false);
        context.assertTrue(MineArena.FOOTBALL.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND, hit)).isAccepted(),
            "Standalone football can be placed in survival");
        var balls = world.getEntitiesByType(MujoBots.BALL, e -> e.squaredDistanceTo(hit.getPos()) < 1);
        context.assertTrue(balls.size() == 1 && stack.getCount() == 2, "Exactly one ball and one consumed item");
        var ball = balls.getFirst();
        try {
            context.assertTrue(Registries.ITEM.getId(MineArena.FOOTBALL).equals(Identifier.of("minearena", "football")),
                "Football has its own MineArena item identity");
            context.assertTrue(MineArena.FOOTBALL != MineArena.ARENA_CAPSULE && stack.getMaxCount() == 16,
                "Football is a separate stackable item, not a scenario capsule");
            context.assertTrue(ball.getPos().distanceTo(hit.getPos().add(0, FootballBallEntity.RADIUS + .001, 0)) < 1e-6,
                "Ball rests just outside the clicked surface");
            context.assertTrue(world.getBlockState(block).isOf(Blocks.STONE) && world.isAir(block.up()),
                "Placement does not edit terrain");
            context.assertTrue(world.getEntitiesByType(MujoBots.ROBOT, e -> true).size() == robots
                && MineArenaState.get(world).match == match, "Placement does not start robots or a match");
            var saved = new NbtCompound();
            context.assertTrue(ball.saveNbt(saved), "Standalone ball can be saved");
            context.assertTrue(saved.getString("id").equals("mujobots:football"), "Existing ball entity save ID is preserved");
        } finally {
            ball.discard();
        }
        context.complete();
    }

    @GameTest(templateName="mujocraft:test_room", tickLimit=40, batchId="minearena_football_item")
    public void creativeOffhandPlacesOnSlabWithoutConsuming(TestContext context) {
        var world = context.getWorld();
        var block = context.getAbsolutePos(new BlockPos(4, 3, 4));
        world.setBlockState(block, Blocks.STONE_SLAB.getDefaultState());
        world.setBlockState(block.up(), Blocks.AIR.getDefaultState());
        var player = context.createMockPlayer(GameMode.CREATIVE);
        var stack = new ItemStack(MineArena.FOOTBALL);
        player.setStackInHand(Hand.OFF_HAND, stack);
        var surface = new Vec3d(block.getX() + .5, block.getY() + .5, block.getZ() + .5);
        var hit = new BlockHitResult(surface, Direction.UP, block, false);
        context.assertTrue(MineArena.FOOTBALL.useOnBlock(new ItemUsageContext(player, Hand.OFF_HAND, hit)).isAccepted(),
            "Creative offhand places a football on a slab");
        var balls = world.getEntitiesByType(MujoBots.BALL, e -> e.squaredDistanceTo(surface) < 1);
        try {
            context.assertTrue(balls.size() == 1 && stack.getCount() == 1, "Creative placement does not consume");
            context.assertTrue(Math.abs(balls.getFirst().getY() - surface.y - FootballBallEntity.RADIUS - .001) < 1e-6,
                "Placement uses the actual half-height hit surface");
        } finally {
            balls.forEach(FootballBallEntity::discard);
        }
        context.complete();
    }

    @GameTest(templateName="mujocraft:test_room", tickLimit=40, batchId="minearena_football_item")
    public void blockedPlacementNeitherSpawnsNorConsumes(TestContext context) {
        var world = context.getWorld();
        var block = context.getAbsolutePos(new BlockPos(4, 3, 4));
        world.setBlockState(block, Blocks.STONE.getDefaultState());
        world.setBlockState(block.up(), Blocks.STONE.getDefaultState());
        int before = world.getEntitiesByType(MujoBots.BALL, e -> true).size();
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        var stack = new ItemStack(MineArena.FOOTBALL, 2);
        player.setStackInHand(Hand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3d.ofBottomCenter(block.up()), Direction.UP, block, false);
        context.assertTrue(MineArena.FOOTBALL.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND, hit)) == ActionResult.FAIL,
            "A ball cannot be placed inside a solid block");
        context.assertTrue(stack.getCount() == 2 && world.getEntitiesByType(MujoBots.BALL, e -> true).size() == before,
            "Failed placement does not consume or spawn");
        context.complete();
    }

    @GameTest(templateName="mujocraft:test_room", tickLimit=40, batchId="minearena_football_item")
    public void sidePlacementOffsetsAlongTheClickedFace(TestContext context) {
        var world = context.getWorld();
        var block = context.getAbsolutePos(new BlockPos(4, 3, 4));
        world.setBlockState(block, Blocks.STONE.getDefaultState());
        world.setBlockState(block.east(), Blocks.AIR.getDefaultState());
        var surface = new Vec3d(block.getX() + 1, block.getY() + .5, block.getZ() + .5);
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        var stack = new ItemStack(MineArena.FOOTBALL, 2);
        player.setStackInHand(Hand.MAIN_HAND, stack);
        var hit = new BlockHitResult(surface, Direction.EAST, block, false);
        context.assertTrue(MineArena.FOOTBALL.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND, hit)).isAccepted(),
            "A football can be placed against a vertical face");
        var balls = world.getEntitiesByType(MujoBots.BALL, e -> e.squaredDistanceTo(surface) < 1);
        try {
            context.assertTrue(balls.size() == 1 && stack.getCount() == 1, "Side placement consumes exactly one item");
            context.assertTrue(balls.getFirst().getPos().distanceTo(surface.add(FootballBallEntity.RADIUS + .001, 0, 0)) < 1e-6,
                "Side placement does not intersect the clicked block");
        } finally {
            balls.forEach(FootballBallEntity::discard);
        }
        context.complete();
    }

    @GameTest(templateName="mujocraft:test_room", tickLimit=60, batchId="minearena_football_item")
    public void standaloneBallFallsOntoTerrainAndKeepsNativeSaveState(TestContext context) {
        var world = context.getWorld();
        var floor = context.getAbsolutePos(new BlockPos(4, 3, 4));
        for (int x = -1; x <= 2; x++) for (int z = -1; z <= 1; z++) {
            world.setBlockState(floor.add(x, 0, z), Blocks.STONE.getDefaultState());
            for (int y = 1; y <= 4; y++) world.setBlockState(floor.add(x, y, z), Blocks.AIR.getDefaultState());
        }
        var block = floor.up(3);
        world.setBlockState(block, Blocks.STONE.getDefaultState());
        var surface = new Vec3d(block.getX() + 1, block.getY() + .5, block.getZ() + .5);
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        player.setStackInHand(Hand.MAIN_HAND, new ItemStack(MineArena.FOOTBALL));
        var hit = new BlockHitResult(surface, Direction.EAST, block, false);
        context.assertTrue(MineArena.FOOTBALL.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND, hit)).isAccepted(),
            "Standalone ball can start above the floor");
        var ball = world.getEntitiesByType(MujoBots.BALL, e -> e.squaredDistanceTo(surface) < 1).getFirst();
        context.waitAndRun(25, () -> {
            try {
                context.assertTrue(Math.abs(ball.getY() - floor.getY() - 1 - FootballBallEntity.RADIUS) < .03,
                    "Native gravity and terrain contacts settle the ball without a robot or match");
                var saved = new NbtCompound();
                context.assertTrue(ball.saveNbt(saved) && saved.getByteArray("native").length > 0,
                    "Standalone ball saves its native physics state");
                var restored = new FootballBallEntity(MujoBots.BALL, world);
                restored.readNbt(saved);
                context.assertTrue(restored.getUuid().equals(ball.getUuid()) && restored.getPos().distanceTo(ball.getPos()) < 1e-6,
                    "Existing ball persistence restores identity and position");
                context.complete();
            } finally {
                ball.discard();
            }
        });
    }
}
