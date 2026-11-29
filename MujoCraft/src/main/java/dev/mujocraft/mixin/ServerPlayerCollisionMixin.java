package dev.mujocraft.mixin;

import dev.mujocraft.collision.EntityCollisions;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayNetworkHandler.class)
public abstract class ServerPlayerCollisionMixin {
    @Inject(method = "isEntityOnAir", at = @At("HEAD"), cancellable = true)
    private void mujocraft$physicalGround(Entity entity, CallbackInfoReturnable<Boolean> callback) {
        if (EntityCollisions.supported(entity)) callback.setReturnValue(false);
    }
}
