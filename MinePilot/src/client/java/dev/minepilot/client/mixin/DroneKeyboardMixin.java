package dev.minepilot.client.mixin;

import dev.minepilot.client.drone.DroneClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.input.KeyboardInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardInput.class)
abstract class DroneKeyboardMixin extends Input {
    @Inject(method = "tick", at = @At("TAIL"))
    private void mujobots$droneControls(boolean slowDown, float multiplier, CallbackInfo ci) {
        if (!DroneClient.controlling()) return;
        movementForward = movementSideways = 0;
        pressingForward = pressingBack = pressingLeft = pressingRight = jumping = sneaking = false;
    }
}
