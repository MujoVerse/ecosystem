package dev.minearena.client;

import dev.minearena.MineArena;
import net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Identifier;

/** Inventory and held-item sphere using the physical ball's original UV texture. */
public final class FootballItemRenderer {
    private static final Identifier TEXTURE = Identifier.of("mujobots", "textures/football/ball_uv.png");
    private static final int LATITUDES = 16, LONGITUDES = 32;

    private FootballItemRenderer() {}

    public static void install() {
        BuiltinItemRendererRegistry.INSTANCE.register(MineArena.FOOTBALL, FootballItemRenderer::render);
    }

    private static void render(ItemStack stack, ModelTransformationMode mode, MatrixStack matrices,
                               VertexConsumerProvider providers, int light, int overlay) {
        matrices.push();
        matrices.translate(.5, .5, .5);
        var vertices = providers.getBuffer(RenderLayer.getEntitySolid(TEXTURE));
        var transform = matrices.peek();
        for (int lat = 0; lat < LATITUDES; lat++) for (int lon = 0; lon < LONGITUDES; lon++) {
            float u0 = (float) lon / LONGITUDES, u1 = (float) (lon + 1) / LONGITUDES;
            float v0 = 1 - (float) lat / LATITUDES, v1 = 1 - (float) (lat + 1) / LATITUDES;
            vertex(vertices, transform, u0, v0, light, overlay);
            vertex(vertices, transform, u0, v1, light, overlay);
            vertex(vertices, transform, u1, v1, light, overlay);
            vertex(vertices, transform, u1, v0, light, overlay);
        }
        matrices.pop();
    }

    private static void vertex(VertexConsumer vertices, MatrixStack.Entry transform, float u, float v,
                               int light, int overlay) {
        double latitude = Math.PI * (.5 - v), longitude = 2 * Math.PI * u;
        float x = (float) (Math.cos(latitude) * Math.cos(longitude));
        float y = (float) Math.sin(latitude);
        float z = (float) (Math.cos(latitude) * Math.sin(longitude));
        vertices.vertex(transform, x * .45f, y * .45f, z * .45f).color(255, 255, 255, 255).texture(u, v)
            .overlay(overlay).light(light).normal(transform, x, y, z);
    }
}
