package dev.minepilot.client.mixin;

import dev.minepilot.client.DriveClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mouse.class)
abstract class DriveMouseMixin {
    @Shadow private double cursorDeltaX;
    @Shadow private double cursorDeltaY;
    @Inject(method="updateMouse",at=@At("HEAD"),cancellable=true)
    private void mujobots$mouse(double timeDelta,CallbackInfo ci){
        MinecraftClient client=MinecraftClient.getInstance();
        if(DriveClient.consumeMouseReset()){cursorDeltaX=0;cursorDeltaY=0;}
        if(DriveClient.headControl()&&client.currentScreen==null&&DriveClient.inputFocused(client)){
            DriveClient.mouseTurn(cursorDeltaX,cursorDeltaY);cursorDeltaX=0;cursorDeltaY=0;ci.cancel();
        }
    }
    @Inject(method="onMouseButton",at=@At("HEAD"),cancellable=true)
    private void mujobots$click(long window,int button,int action,int mods,CallbackInfo ci){
        MinecraftClient client=MinecraftClient.getInstance();
        // Do not feed attack/use bindings while driving. Remapped robot
        // actions still work without leaking clicks to vanilla block use.
        if(DriveClient.driving()&&client.currentScreen==null&&(button==0||button==1)){
            DriveClient.mouseCommand(button,action);
            ci.cancel();
        }
    }
}
