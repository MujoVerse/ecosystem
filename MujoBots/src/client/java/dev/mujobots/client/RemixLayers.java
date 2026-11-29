package dev.mujobots.client;

import dev.mujobots.client.mixin.RenderLayerAccessor;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderPhase;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.Map;

/**
 * NVIDIA RTX Remix for Minecraft captures at most 4096 vertices per RenderLayer per entity
 * (RemixCapturingConsumer.MAX_VERTICES) and silently drops the rest. Robot meshes are far
 * larger, so in Remix mode each ~1000-triangle chunk gets its own entity-solid layer:
 * identical render state, distinct layer identity, hence its own capture budget.
 */
final class RemixLayers extends RenderPhase {
    /** Triangles per layer: drawn as degenerate quads (4 vertices) -> 4000 of 4096. */
    static final int TRIANGLES_PER_LAYER = 1000;
    private static final Map<Identifier, Map<Integer, RenderLayer>> LAYERS = new HashMap<>();

    private RemixLayers() { super("mujobots_remix", () -> {}, () -> {}); }

    static RenderLayer layer(Identifier texture, int chunk) {
        if (chunk == 0) return RenderLayer.getEntitySolid(texture);
        return LAYERS.computeIfAbsent(texture, t -> new HashMap<>()).computeIfAbsent(chunk, c -> {
            RenderLayer.MultiPhaseParameters parameters = RenderLayer.MultiPhaseParameters.builder()
                .program(ENTITY_SOLID_PROGRAM)
                .texture(new RenderPhase.Texture(texture, false, false))
                .transparency(NO_TRANSPARENCY)
                .lightmap(ENABLE_LIGHTMAP)
                .overlay(ENABLE_OVERLAY_COLOR)
                .build(true);
            return RenderLayerAccessor.mujobots$of("mujobots_remix_" + c, VertexFormats.POSITION_COLOR_TEXTURE_OVERLAY_LIGHT_NORMAL,
                VertexFormat.DrawMode.QUADS, 1536, parameters);
        });
    }
}
