package dev.mujobots.client;

import net.minecraft.client.render.*;
import net.minecraft.client.util.math.MatrixStack;

/** A visible neutral wire box; no robot assets or physics are needed. */
final class MissingPackRenderer {
    private MissingPackRenderer() {}
    static void draw(MatrixStack matrices,VertexConsumerProvider providers) {
        WorldRenderer.drawBox(matrices,providers.getBuffer(RenderLayer.getLines()),-.3,-.7,-.3,.3,.7,.3,.65f,.65f,.7f,1f);
    }
}
