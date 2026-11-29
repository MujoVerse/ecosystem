package dev.minepilot.client.mixin;

import dev.minepilot.client.DriveClient;
import dev.minepilot.client.drone.DroneClient;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.util.math.MatrixStack;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
abstract class DrivePresentationMixin {
    @Inject(method="renderHand",at=@At("HEAD"),cancellable=true)
    private void mujobots$noHumanHand(Camera camera,float delta,Matrix4f matrix,CallbackInfo ci){
        if(DriveClient.driving()||DroneClient.onboard())ci.cancel();
    }

    @Inject(method={"bobView","tiltViewWhenHurt"},at=@At("HEAD"),cancellable=true)
    private void minepilot$droneViewMotion(MatrixStack matrices,float delta,CallbackInfo ci){
        if(DroneClient.onboard())ci.cancel();
    }

    @Inject(method="getFov",at=@At("HEAD"),cancellable=true)
    private void minepilot$fpvLens(Camera camera,float delta,boolean worldView,CallbackInfoReturnable<Double> ci){
        double fov=DroneClient.cameraFov();
        if(worldView&&fov>0)ci.setReturnValue(fov);
    }
}
