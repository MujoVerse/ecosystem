package dev.mujocraft.mixin;

import dev.mujocraft.collision.*;
import net.minecraft.entity.Entity;
import net.minecraft.entity.MovementType;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(Entity.class)
public abstract class EntityCollisionMixin implements CollisionEntity {
    @Unique private final EntityContact mujocraft$contact = new EntityContact();
    @Override public EntityContact mujocraft$contact() { return mujocraft$contact; }
    @Invoker("adjustMovementForCollisions")
    public abstract Vec3d mujocraft$vanillaMovement(Vec3d movement);

    @Inject(method = "adjustMovementForCollisions(Lnet/minecraft/util/math/Vec3d;)Lnet/minecraft/util/math/Vec3d;", at = @At("RETURN"), cancellable = true)
    private void mujocraft$collide(Vec3d requested, CallbackInfoReturnable<Vec3d> result) {
        result.setReturnValue(EntityCollisions.adjust((Entity) (Object) this, requested, result.getReturnValue()));
    }
    @ModifyVariable(method = "move", at = @At("HEAD"), argsOnly = true)
    private Vec3d mujocraft$jump(Vec3d movement) { return EntityCollisions.prepareMove((Entity) (Object) this, movement); }

    @Inject(method = "move", at = @At("TAIL"))
    private void mujocraft$support(MovementType type, Vec3d movement, CallbackInfo callback) {
        EntityCollisions.finishMove((Entity) (Object) this);
    }
    @Inject(method = "setPosition(DDD)V", at = @At("HEAD"))
    private void mujocraft$teleport(double x, double y, double z, CallbackInfo callback) {
        Entity entity = (Entity) (Object) this;
        if (mujocraft$contact != null && entity.getPos().squaredDistanceTo(x, y, z) > 64) mujocraft$contact.clear();
    }
    @Inject(method = "remove", at = @At("HEAD"))
    private void mujocraft$remove(Entity.RemovalReason reason, CallbackInfo callback) { mujocraft$contact.clear(); }
}
