package dev.minepilot.client.mixin;

import dev.minepilot.client.DriveClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The human inventory bar has no action while the robot owns movement. */
@Mixin(InGameHud.class)
abstract class DriveHotbarMixin {
    @Inject(method="renderHotbar",at=@At("HEAD"),cancellable=true)
    private void minepilot$hideHotbar(DrawContext draw,RenderTickCounter counter,CallbackInfo ci){
        if(DriveClient.driving())ci.cancel();
    }
    @Inject(method="setOverlayMessage",at=@At("HEAD"),cancellable=true)
    private void minepilot$omitVanillaDismountHint(Text message,boolean tinted,CallbackInfo ci){
        if(DriveClient.driving()&&message.getContent() instanceof TranslatableTextContent content
            &&"mount.onboard".equals(content.getKey()))ci.cancel();
    }
}
