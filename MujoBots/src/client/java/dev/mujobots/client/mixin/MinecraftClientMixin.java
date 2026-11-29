package dev.mujobots.client.mixin;

import dev.mujobots.client.ClientScript;
import dev.mujobots.client.RobotCapsuleRenderer;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    // Yarn 1.21.1: GameRenderer.render (including Iris's final composite) has
    // returned and endWrite has run. The main colour texture is complete, and
    // draw(II)V / Window.swapBuffers have not presented it yet.
    @Inject(method = "render(Z)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gl/Framebuffer;draw(II)V"))
    private void mujobots$captureFinishedFrame(boolean tick, CallbackInfo ci) {
        var client=(MinecraftClient)(Object)this;
        ClientScript.captureFrame(client);
        RobotCapsuleRenderer.bakeNext(client);
    }
}
