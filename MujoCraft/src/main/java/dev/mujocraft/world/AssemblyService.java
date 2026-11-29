package dev.mujocraft.world;

import dev.mujocraft.MujoCraft;
import dev.mujocraft.entity.StructureEntity;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Server-thread transaction: capture all contents, remove as a batch, compile, then expose the entity. */
public final class AssemblyService {
    private AssemblyService() {}

    public static StructureEntity assemble(ServerWorld world, BlockPos first, BlockPos second) {
        BlockPos min = new BlockPos(Math.min(first.getX(), second.getX()), Math.min(first.getY(), second.getY()), Math.min(first.getZ(), second.getZ()));
        BlockPos max = new BlockPos(Math.max(first.getX(), second.getX()), Math.max(first.getY(), second.getY()), Math.max(first.getZ(), second.getZ()));
        StructureDefinition definition = StructureDefinition.capture(world, min, max);
        StructureEntity entity = new StructureEntity(MujoCraft.STRUCTURE, world);
        entity.initialize(definition, Vec3d.of(min).add(definition.pivot()));
        PhysicsWorld physics = PhysicsWorld.get(world);
        try {
            // FORCE_STATE suppresses state-shape replacement; no neighbor notification can
            // break another selected block halfway through this server-thread transaction.
            for (var cell : definition.cells()) {
                world.setBlockState(min.add(cell.x(), cell.y(), cell.z()), Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
            }
            physics.register(entity);
            physics.prepareScene();
            if (!world.spawnEntity(entity)) throw new IllegalStateException("Minecraft rejected the assembled entity");
        } catch (RuntimeException | LinkageError failure) {
            physics.unregister(entity);
            entity.discard();
            for (var cell : definition.cells()) {
                world.setBlockState(min.add(cell.x(), cell.y(), cell.z()), cell.state(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
            }
            throw failure;
        }
        // Notify neighbors only after the complete selection has committed.
        for (var cell : definition.cells()) {
            world.updateNeighbors(min.add(cell.x(), cell.y(), cell.z()), cell.state().getBlock());
        }
        return entity;
    }
}
