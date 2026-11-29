package dev.mujobots.client.mixin;

import dev.mujobots.client.CinematicCamera;
import dev.mujobots.api.client.RobotViewHooks;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lets a running cinematic path own the camera for this frame (no effect otherwise). */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setPos(Vec3d pos);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "update", at = @At("TAIL"))
    private void mujobots$cinematic(BlockView area, Entity focused, boolean thirdPerson, boolean inverseView,
                                     float tickDelta, CallbackInfo ci) {
        if (RobotViewHooks.playerCameraActive()) return;
        CinematicCamera.Pose pose = CinematicCamera.pose(tickDelta);
        if (pose == null) return;
        setRotation(pose.yaw(), pose.pitch());
        setPos(pose.position());
    }
}
