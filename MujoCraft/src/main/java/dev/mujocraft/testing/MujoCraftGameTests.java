package dev.mujocraft.testing;

import dev.mujocraft.MujoCraft;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.world.AssemblyService;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** A real Minecraft server path: block capture -> native contact -> live edit -> persistence. */
public final class MujoCraftGameTests implements FabricGameTest {
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 180)
    public void assembledBodyContactsTerrainAndSurvivesEdits(TestContext context) {
        var world = context.getWorld();
        BlockPos origin = context.getAbsolutePos(BlockPos.ORIGIN);
        for (int x = 0; x < 7; x++) for (int z = 0; z < 7; z++) {
            world.setBlockState(origin.add(x, 3, z), Blocks.STONE.getDefaultState());
        }
        BlockPos source = origin.add(3, 7, 3);
        world.setBlockState(source, Blocks.OAK_PLANKS.getDefaultState());
        StructureEntity body = AssemblyService.assemble(world, source, source);
        context.assertTrue(world.isAir(source), "Assembly must remove the original block");
        context.assertTrue(body.definition().cells().size() == 1, "Assembly must retain its block content");
        context.waitAndRun(70, () -> {
            double expected = origin.getY() + 4.5;
            context.assertTrue(Math.abs(body.getY() - expected) < 0.05,
                "Body must rest on the actual Minecraft stone floor; y=" + body.getY() + " expected=" + expected);
            NbtCompound saved = body.writeNbt(new NbtCompound());
            StructureEntity restored = new StructureEntity(MujoCraft.STRUCTURE, world);
            restored.readNbt(saved);
            context.assertTrue(restored.definition().toNbt().equals(body.definition().toNbt()), "Block contents and collision geometry must round-trip");
            context.assertTrue(restored.getPos().distanceTo(body.getPos()) < 1e-8, "Position must round-trip");
            // Exercise persistence with a non-identity quaternion and nonzero motion.
            StructureEntity moving = new StructureEntity(MujoCraft.STRUCTURE, world);
            moving.initialize(body.definition(), body.getPos());
            double[] state = {2, 3, 4, .5, .5, .5, .5, .3, -.4, .5, .6, -.7, .8};
            moving.acceptNativeState(state, Vec3d.ZERO);
            StructureEntity motionCopy = new StructureEntity(MujoCraft.STRUCTURE, world);
            motionCopy.readNbt(moving.writeNbt(new NbtCompound()));
            double[] roundTrip = motionCopy.nativeState(Vec3d.ZERO);
            for (int i = 0; i < state.length; i++) {
                context.assertTrue(Math.abs(state[i] - roundTrip[i]) < 1e-6, "Dynamic state component " + i + " must round-trip");
            }
            var commands = world.getServer().getCommandManager().getDispatcher();
            var sourceContext = world.getServer().getCommandSource().withWorld(world).withPosition(body.getPos());
            try {
                context.assertTrue(commands.execute("mujocraft", sourceContext) == 1, "Bare command must show help");
                context.assertTrue(commands.execute("mujocraft impulse 0 700 0", sourceContext) == 1, "Nearest-body impulse command must execute");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new IllegalStateException("User command path failed", e);
            }
            context.assertTrue(body.physicalVelocity().y > 0.8, "A 700 N·s impulse on the 700 kg cube must add 1 m/s upwards");
            try {
                context.assertTrue(commands.execute("mujocraft impulse " + body.getUuidAsString() + " 0 -700 0", sourceContext) == 1,
                    "Explicit UUID impulse command must remain supported");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new IllegalStateException("Explicit impulse path failed", e);
            }
            for (int x = 2; x <= 4; x++) for (int z = 2; z <= 4; z++) {
                world.setBlockState(origin.add(x, 3, z), Blocks.AIR.getDefaultState());
            }
            context.waitAndRun(35, () -> {
                context.assertTrue(body.getY() < expected - 0.5, "Removing support must cause physical fall, without auto-reset");
                MujoCraft.LOGGER.info("MujoCraft GameTest verified: {}", PhysicsWorld.get(world).status());
                body.discard();
                context.complete();
            });
        });
    }

    @GameTest(templateName = "mujocraft:test_room")
    public void rejectedAssemblyLeavesBlocksAndInventory(TestContext context) {
        var world = context.getWorld();
        BlockPos first = context.getAbsolutePos(new BlockPos(0, 2, 0));
        BlockPos chestPos = first.east();
        world.setBlockState(first, Blocks.STONE.getDefaultState());
        world.setBlockState(chestPos, Blocks.CHEST.getDefaultState());
        var chest = (net.minecraft.block.entity.ChestBlockEntity) world.getBlockEntity(chestPos);
        chest.setStack(0, new net.minecraft.item.ItemStack(net.minecraft.item.Items.DIAMOND, 3));
        boolean rejected = false;
        try { AssemblyService.assemble(world, first, chestPos); }
        catch (IllegalArgumentException expected) { rejected = true; }
        context.assertTrue(rejected, "A block-entity assembly must be rejected");
        context.assertTrue(world.getBlockState(first).isOf(Blocks.STONE), "Earlier selected blocks must remain");
        context.assertTrue(world.getBlockEntity(chestPos) == chest && chest.getStack(0).getCount() == 3, "Chest and its inventory must remain");
        context.complete();
    }
}
