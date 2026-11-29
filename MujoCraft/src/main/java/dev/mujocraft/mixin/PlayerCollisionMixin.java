package dev.mujocraft.mixin;

import dev.mujocraft.collision.EntityCollisions;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerEntity.class)
public abstract class PlayerCollisionMixin {
    @Inject(method = "adjustMovementForSneaking", at = @At("HEAD"), cancellable = true)
    private void mujocraft$ledge(Vec3d movement, MovementType type, CallbackInfoReturnable<Vec3d> callback) {
        if (type != MovementType.SELF && type != MovementType.PLAYER) return;
        Vec3d adjusted = EntityCollisions.sneak((PlayerEntity) (Object) this, movement);
        if (adjusted != null) callback.setReturnValue(adjusted);
    }
}
