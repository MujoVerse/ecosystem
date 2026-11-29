package dev.minepilot.client.mixin;

import dev.minepilot.client.AgentLabels;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class AgentLabelMixin<T extends Entity> {
    @Shadow protected abstract void renderLabelIfPresent(T entity,Text text,MatrixStack matrices,VertexConsumerProvider vertices,int light,float tickDelta);
    @Inject(method="render",at=@At("TAIL"))
    private void minepilot$agentLabel(T entity,float yaw,float tickDelta,MatrixStack matrices,VertexConsumerProvider vertices,int light,CallbackInfo ci) {
        // The vanilla F1 (hide HUD) toggle also hides this label, so cinematic shots stay clean.
        if(AgentLabels.driven(entity.getId())&&!net.minecraft.client.MinecraftClient.getInstance().options.hudHidden)
            renderLabelIfPresent(entity,Text.literal("由 agent 驾驶 / driven by agent"),matrices,vertices,light,tickDelta);
    }
}
