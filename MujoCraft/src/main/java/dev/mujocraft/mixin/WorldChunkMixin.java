package dev.mujocraft.mixin;

import dev.mujocraft.world.PhysicsWorld;
import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Covers player, command, neighbor, piston and programmatic terrain changes. */
@Mixin(WorldChunk.class)
public abstract class WorldChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void mujocraft$terrainChanged(BlockPos position, BlockState state, boolean moved,
                                         CallbackInfoReturnable<BlockState> result) {
        if (result.getReturnValue() != null && ((WorldChunk)(Object)this).getWorld() instanceof ServerWorld world)
            PhysicsWorld.terrainChanged(world, position);
    }
}
