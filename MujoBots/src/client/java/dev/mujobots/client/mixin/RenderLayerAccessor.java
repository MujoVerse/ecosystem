package dev.mujobots.client.mixin;

import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Access to RenderLayer.of(...) for numbered RTX Remix capture layers. */
@Mixin(RenderLayer.class)
public interface RenderLayerAccessor {
    @Invoker("of")
    static RenderLayer.MultiPhase mujobots$of(String name, VertexFormat format, VertexFormat.DrawMode mode, int bufferSize,
                                                RenderLayer.MultiPhaseParameters parameters) {
        throw new AssertionError();
    }
}
