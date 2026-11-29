package dev.mujobots.client;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * Decides whether robots must render through vanilla {@code VertexConsumerProvider}s
 * instead of the custom GPU-buffer shader path.
 *
 * <ul>
 *   <li>NVIDIA RTX Remix for Minecraft captures entities only through the provider it
 *       passes to the entity renderer; direct GL draws would be invisible.</li>
 *   <li>Iris ignores mod core shaders while a shader pack is active; vanilla entity
 *       render layers receive the pack's lighting and shadows.</li>
 *   <li>{@code -Dmujobots.portableRender=true|false} forces either path.</li>
 * </ul>
 */
public final class PortableRender {
    private static final Logger LOGGER = LoggerFactory.getLogger("MujoBots/PortableRender");
    private static final boolean REMIX = FabricLoader.getInstance().isModLoaded("rtx-remix-renderer")
        || Boolean.getBoolean("mujobots.remixChunks");
    private static final String FORCED = System.getProperty("mujobots.portableRender");
    private static Object irisApi;
    private static Method shaderPackInUse;
    private static boolean irisResolved;

    static {
        LOGGER.info("Robot render path: remix={} forced={} (iris shader packs checked per frame)", REMIX, FORCED);
    }

    private PortableRender() {}

    /** Draw body-frame triangle soups through a vanilla entity layer (captured by RTX Remix, lit by Iris). */
    public static void draw(java.util.List<SilhouetteShadow.Part> parts, java.util.List<float[]> colors,
                            dev.mujobots.render.PoseTimeline.Sample sample, net.minecraft.client.util.math.MatrixStack matrices,
                            net.minecraft.client.render.VertexConsumerProvider providers, int light) {
        var white = net.minecraft.util.Identifier.of("minecraft", "textures/misc/white.png");
        var consumer = providers.getBuffer(net.minecraft.client.render.RenderLayer.getEntitySolid(white));
        int overlay = net.minecraft.client.render.OverlayTexture.DEFAULT_UV;
        int emitted = 0, chunk = 0;
        for (int index = 0; index < parts.size(); index++) {
            SilhouetteShadow.Part part = parts.get(index);
            float[] color = colors.get(index);
            if (color == null) continue;
            float[] position = sample.linkPosition(part.body());
            matrices.push();
            matrices.translate(position[0], position[1], position[2]);
            matrices.multiply(sample.rotation(part.body()));
            var entry = matrices.peek();
            float[] c = part.corners();
            for (int i = 0; i < c.length; i += 18) {
                if (REMIX && emitted++ == RemixLayers.TRIANGLES_PER_LAYER) {
                    emitted = 1;
                    consumer = providers.getBuffer(RemixLayers.layer(white, ++chunk));
                }
                for (int k = 0; k < 4; k++) { // triangle as a degenerate quad
                    int o = i + Math.min(k, 2) * 6;
                    consumer.vertex(entry, c[o], c[o + 1], c[o + 2]).color(color[0], color[1], color[2], 1f).texture(0, 0)
                        .overlay(overlay).light(light).normal(entry, c[o + 3], c[o + 4], c[o + 5]);
                }
            }
            matrices.pop();
        }
    }

    /**
     * Textured variant: corners carry uv (8 floats each); one texture per part (null = white).
     * Vertex colour multiplies the texture, matching the MujoBots shader's BaseColor * albedo.
     */
    public static void drawTextured(java.util.List<float[]> corners, int[] bodies, java.util.List<net.minecraft.util.Identifier> textures,
                                    java.util.List<float[]> colors, dev.mujobots.render.PoseTimeline.Sample sample,
                                    net.minecraft.client.util.math.MatrixStack matrices,
                                    net.minecraft.client.render.VertexConsumerProvider providers, int light) {
        var white = net.minecraft.util.Identifier.of("minecraft", "textures/misc/white.png");
        int overlay = net.minecraft.client.render.OverlayTexture.DEFAULT_UV;
        java.util.Map<net.minecraft.util.Identifier, Integer> chunks = new java.util.HashMap<>(), used = new java.util.HashMap<>();
        for (int index = 0; index < corners.size(); index++) {
            float[] color = colors.get(index);
            if (color == null) continue;
            var texture = textures.get(index) == null ? white : textures.get(index);
            int chunk = chunks.getOrDefault(texture, 0), emitted = used.getOrDefault(texture, 0);
            var consumer = providers.getBuffer(REMIX ? RemixLayers.layer(texture, chunk)
                : net.minecraft.client.render.RenderLayer.getEntitySolid(texture));
            float[] position = sample.linkPosition(bodies[index]);
            matrices.push();
            matrices.translate(position[0], position[1], position[2]);
            matrices.multiply(sample.rotation(bodies[index]));
            var entry = matrices.peek();
            float[] c = corners.get(index);
            for (int i = 0; i < c.length; i += 24) {
                if (REMIX && emitted++ == RemixLayers.TRIANGLES_PER_LAYER) {
                    emitted = 1;
                    consumer = providers.getBuffer(RemixLayers.layer(texture, ++chunk));
                }
                for (int k = 0; k < 4; k++) {
                    int o = i + Math.min(k, 2) * 8;
                    consumer.vertex(entry, c[o], c[o + 1], c[o + 2]).color(color[0], color[1], color[2], 1f)
                        .texture(c[o + 6], c[o + 7]).overlay(overlay).light(light).normal(entry, c[o + 3], c[o + 4], c[o + 5]);
                }
            }
            chunks.put(texture, chunk);
            used.put(texture, emitted);
            matrices.pop();
        }
    }

    /**
     * Vertex colour for vanilla entity lighting that reproduces the MujoBots shader's relative
     * brightness: evaluates robot.fsh (GGX + sky ambient + tone map) at a typical view/light
     * configuration and normalises by a matte white reference. Without this, dark metals
     * (graphite joints, rubber) render near black and white panels look washed out.
     */
    public static float[] appearance(float r, float g, float b, float metallic, float smoothness) {
        float reference = shade(1f, 0f, .3f, 0);
        return new float[]{Math.min(1, shade(r, metallic, smoothness, 0) / reference),
            Math.min(1, shade(g, metallic, smoothness, 1) / reference), Math.min(1, shade(b, metallic, smoothness, 2) / reference)};
    }

    private static final float[] SKY = {.12f + (.62f - .12f) * .75f, .15f + (.70f - .15f) * .75f, .19f + (.82f - .19f) * .75f};

    private static float shade(float base, float metal, float gloss, int channel) {
        double albedo = Math.pow(Math.max(base, 0), 2.2);
        double nl = .7, nv = 1, nh = Math.cos(Math.acos(nl) / 2), hv = nh;
        double rough = Math.max(.055, 1 - gloss), a2 = Math.pow(rough, 4);
        double d = nh * nh * (a2 - 1) + 1, distribution = a2 / Math.max(Math.PI * d * d, 1e-5);
        double k = (rough + 1) * (rough + 1) / 8;
        double geometry = nv / (nv * (1 - k) + k) * nl / Math.max(nl * (1 - k) + k, 1e-4);
        double f0 = .04 + (albedo - .04) * metal;
        double fresnel = f0 + (1 - f0) * Math.pow(1 - hv, 5);
        double specular = distribution * geometry * fresnel / Math.max(4 * nv * nl, 1e-4);
        double diffuse = (1 - fresnel) * (1 - metal) * albedo / Math.PI;
        double ambient = albedo * (1 - metal) * .2 + SKY[channel] * f0 * (.35 + .35 * gloss);
        double lit = ambient + (diffuse + specular) * nl * 2.2;
        lit = lit / (lit + 1);
        return (float) Math.pow(lit, 1 / 2.2);
    }

    public static boolean active() {
        if (FORCED != null) return Boolean.parseBoolean(FORCED);
        return REMIX || irisShaderPackInUse();
    }

    private static boolean irisShaderPackInUse() {
        if (!irisResolved) {
            irisResolved = true;
            if (FabricLoader.getInstance().isModLoaded("iris")) {
                try {
                    Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                    irisApi = api.getMethod("getInstance").invoke(null);
                    shaderPackInUse = api.getMethod("isShaderPackInUse");
                } catch (ReflectiveOperationException | LinkageError failure) {
                    LOGGER.warn("Iris present but its API is unavailable; using MujoBots shaders: {}", failure.toString());
                }
            }
        }
        if (shaderPackInUse == null) return false;
        try {
            return (boolean) shaderPackInUse.invoke(irisApi);
        } catch (ReflectiveOperationException failure) {
            shaderPackInUse = null;
            return false;
        }
    }
}
