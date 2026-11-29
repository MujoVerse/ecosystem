package dev.minepilot.client.mixin;

import dev.minepilot.client.DriveClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerEntity.class)
abstract class DrivePlayerMixin {
    @Inject(method="tickMovement",at=@At("TAIL"))
    private void mujobots$keepSneakForFineControl(CallbackInfo ci){
        ClientPlayerEntity player=(ClientPlayerEntity)(Object)this;
        if(DriveClient.driving())player.input.sneaking=false;
    }
}
