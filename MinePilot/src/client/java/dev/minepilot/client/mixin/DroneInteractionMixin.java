package dev.minepilot.client.mixin;

import dev.minepilot.client.drone.DroneClient;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Flight input must not also place, break, or attack with the ground operator. */
@Mixin(MinecraftClient.class)
abstract class DroneInteractionMixin {
    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    private void minepilot$droneAttack(CallbackInfoReturnable<Boolean> ci) {
        if (DroneClient.controlling()) ci.setReturnValue(false);
    }

    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void minepilot$droneUse(CallbackInfo ci) {
        if (DroneClient.controlling()) ci.cancel();
    }

    @Inject(method = "handleBlockBreaking", at = @At("HEAD"), cancellable = true)
    private void minepilot$droneBreak(boolean breaking, CallbackInfo ci) {
        if (breaking && DroneClient.controlling()) ci.cancel();
    }
}
