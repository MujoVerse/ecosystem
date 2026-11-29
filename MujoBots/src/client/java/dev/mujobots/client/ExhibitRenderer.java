package dev.mujobots.client;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.mujobots.exhibit.ExhibitEntity;
import dev.mujobots.exhibit.ExhibitLibrary;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BuiltBuffer;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Renders any exported exhibit robot with the shared MujoBots robot shader. */
public final class ExhibitRenderer extends EntityRenderer<ExhibitEntity> {
    private static final Logger LOGGER = LoggerFactory.getLogger("MujoBots/ExhibitRenderer");
    private static final Identifier WHITE = Identifier.of("minecraft", "textures/misc/white.png");
    public static ShaderProgram shader;

    /** Triangle soup in body frame: 6 floats (position, normal) per corner; GPU buffer created on demand. */
    private static final class Mesh {
        final int body;
        final float[] color, corners;
        final float metallic, smoothness;
        VertexBuffer buffer;
        Mesh(int body, float[] color, float metallic, float smoothness, float[] corners) {
            this.body = body; this.color = color; this.metallic = metallic; this.smoothness = smoothness; this.corners = corners;
        }
        VertexBuffer gpu() {
            if (buffer != null) return buffer;
            int count = corners.length / 6;
            try (BufferAllocator allocator = new BufferAllocator(count * VertexFormats.POSITION_TEXTURE_COLOR_NORMAL.getVertexSizeByte())) {
                BufferBuilder builder = new BufferBuilder(allocator, VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_TEXTURE_COLOR_NORMAL);
                for (int i = 0; i < corners.length; i += 6) {
                    builder.vertex(corners[i], corners[i + 1], corners[i + 2]).texture(0, 0).color(-1)
                        .normal(corners[i + 3], corners[i + 4], corners[i + 5]);
                }
                buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                buffer.bind();
                try (BuiltBuffer built = builder.end()) { buffer.upload(built); }
                VertexBuffer.unbind();
            }
            return buffer;
        }
        void close() { if (buffer != null) buffer.close(); buffer = null; }
    }
    private static final Map<String, List<Mesh>> MESHES = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();

    private static final Map<String, List<SilhouetteShadow.Part>> SHADOW_PARTS = new HashMap<>();

    public ExhibitRenderer(EntityRendererFactory.Context context) { super(context); shadowRadius = 0; }

    /** Releases GPU buffers (shader reload / shutdown); CPU geometry is kept. */
    public static void clearMeshes() {
        MESHES.values().forEach(list -> list.forEach(Mesh::close));
        FAILED.clear();
    }

    private static List<Mesh> meshes(ExhibitLibrary.Robot robot) {
        List<Mesh> cached = MESHES.get(robot.id());
        if (cached != null || FAILED.contains(robot.id())) return cached;
        try {
            List<Mesh> loaded = loadMeshes(robot);
            MESHES.put(robot.id(), loaded);
            return loaded;
        } catch (IOException | RuntimeException failure) {
            FAILED.add(robot.id());
            LOGGER.error("Cannot load exhibit meshes for {}: {}", robot.id(), failure.toString());
            return null;
        }
    }

    private static List<Mesh> loadMeshes(ExhibitLibrary.Robot robot) throws IOException {
        List<Mesh> loaded = new ArrayList<>();
        for (var entry : robot.meshes()) {
            JsonObject mesh = entry.getAsJsonObject();
            var rgba = mesh.getAsJsonArray("color");
            float[] color = {rgba.get(0).getAsFloat(), rgba.get(1).getAsFloat(), rgba.get(2).getAsFloat(), rgba.get(3).getAsFloat()};
            loaded.add(new Mesh(robot.bodyIndex(mesh.get("body").getAsString()), color,
                mesh.get("metallic").getAsFloat(), mesh.get("smoothness").getAsFloat(),
                read(robot.id() + "/" + mesh.get("resource").getAsString())));
        }
        return loaded;
    }

    static RobotCapsuleRenderer.Geometry prepareCapsule(ExhibitLibrary.Robot robot,
            dev.mujobots.render.PoseTimeline.Sample sample,int light) {
        if(robot.visualSource()!=null)return RobotRenderer.prepareCapsule(robot.visualSource(),sample,robot::bodyIndex,light);
        try {
            var meshes=loadMeshes(robot);
            var parts=portableParts(meshes);
            var colors=portableColors(meshes);
            return new RobotCapsuleRenderer.Geometry(parts,(matrices,vertices)->
                PortableRender.draw(parts,colors,sample,matrices,vertices,light));
        } catch(IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    static float[] read(String path) throws IOException {
        return RvMesh.corners(ExhibitLibrary.ROOT + path);
    }

    static List<SilhouetteShadow.Part> previewParts(ExhibitLibrary.Robot robot) {
        if(robot.visualSource()!=null)return RobotRenderer.shadowParts(robot.visualSource().id(),robot::bodyIndex);
        var loaded=meshes(robot);
        return loaded==null?List.of():loaded.stream().map(m->new SilhouetteShadow.Part(m.corners,m.body)).toList();
    }

    static void drawPreview(ExhibitLibrary.Robot robot,dev.mujobots.render.PoseTimeline.Sample sample,
                            MatrixStack matrices,VertexConsumerProvider vertices) {
        if(robot.visualSource()!=null)RobotRenderer.drawPreview(robot.visualSource().id(),sample,robot::bodyIndex,matrices,vertices,0xf000f0);
        else {
            var loaded=meshes(robot);
            if(loaded!=null)drawPortable(robot.id(),loaded,sample,matrices,vertices,0xf000f0);
        }
    }

    @Override public void render(ExhibitEntity exhibit, float yaw, float delta, MatrixStack matrices,
                                 VertexConsumerProvider providers, int light) {
        super.render(exhibit, yaw, delta, matrices, providers, light);
        ExhibitLibrary.Robot robot = exhibit.robot();
        ExhibitLibrary.Clip clip = exhibit.clip();
        if (robot == null || clip == null) {
            MissingPackRenderer.draw(matrices,providers);
            renderLabelIfPresent(exhibit,net.minecraft.text.Text.literal("needs MujoBots exhibit pack: "+exhibit.robotId()),matrices,providers,light,delta);
            return;
        }
        boolean portable = PortableRender.active();
        if (!portable && shader == null) return;
        double frame = exhibit.frame(delta);
        var sample = clip.sample(frame);
        String borrowed = robot.visualSource() == null ? null : robot.visualSource().id();
        List<Mesh> meshes = borrowed == null ? meshes(robot) : null;
        if (borrowed == null && meshes == null) return;
        if (!portable) {
            // Iris/Remix cast real shadows; the vanilla path gets a projected silhouette.
            List<SilhouetteShadow.Part> parts = borrowed != null ? RobotRenderer.shadowParts(borrowed, robot::bodyIndex)
                : SHADOW_PARTS.computeIfAbsent(robot.id(),
                id -> SilhouetteShadow.proxies(meshes.stream().map(m -> m.corners).toList(),
                    meshes.stream().mapToInt(m -> m.body).toArray()));
            long poseKey = Math.round(clip.wrap(frame) * 2);
            SilhouetteShadow.draw(exhibit, exhibit.getLerpedPos(delta), sample, net.minecraft.util.math.Vec3d.ZERO, parts,
                exhibit.getYaw(), exhibit.scale(), poseKey, delta, matrices, providers);
        }
        matrices.push();
        // Exported models face MuJoCo +x (Minecraft +x); entity yaw 0 faces +z.
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-(exhibit.getYaw() + 90f)));
        float scale = exhibit.scale();
        matrices.scale(scale, scale, scale);
        matrices.translate(sample.rootX(), sample.rootY(), sample.rootZ());
        if (borrowed != null) RobotRenderer.drawVisualPose(borrowed, sample, robot::bodyIndex, matrices, providers, light);
        else if (portable) drawPortable(robot.id(), meshes, sample, matrices, providers, light);
        else drawShader(meshes, sample, matrices, light);
        matrices.pop();
    }

    /** Custom PBR-ish shader with static GPU buffers (default, fastest). */
    private static void drawShader(List<Mesh> meshes, dev.mujobots.render.PoseTimeline.Sample sample, MatrixStack matrices, int light) {
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.setShader(() -> shader);
        float brightness = Math.max((light & 0xffff) / 240f, (light >>> 16) / 240f);
        shader.getUniformOrDefault("LightLevel").set(Math.max(.12f, brightness));
        shader.getUniformOrDefault("HasTexture").set(0f);
        RenderSystem.setShaderTexture(0, WHITE);
        RenderSystem.setShaderTexture(3, WHITE);
        for (Mesh mesh : meshes) {
            float[] position = sample.linkPosition(mesh.body);
            matrices.push();
            matrices.translate(position[0], position[1], position[2]);
            matrices.multiply(sample.rotation(mesh.body));
            shader.getUniformOrDefault("BaseColor").set(mesh.color[0], mesh.color[1], mesh.color[2], mesh.color[3]);
            shader.getUniformOrDefault("Metallic").set(mesh.metallic);
            shader.getUniformOrDefault("Smoothness").set(mesh.smoothness);
            VertexBuffer buffer = mesh.gpu();
            buffer.bind();
            buffer.draw(new Matrix4f(RenderSystem.getModelViewMatrix()).mul(matrices.peek().getPositionMatrix()),
                RenderSystem.getProjectionMatrix(), shader);
            matrices.pop();
        }
        VertexBuffer.unbind();
    }

    /**
     * Vanilla entity layer through the caller's provider: visible to RTX Remix capture and
     * lit by Iris shader packs. Triangles are emitted as degenerate quads.
     */
    private static final Map<String, List<SilhouetteShadow.Part>> PORTABLE_PARTS = new HashMap<>();
    private static final Map<String, List<float[]>> PORTABLE_COLORS = new HashMap<>();

    /** Vanilla entity layers via the shared path (RTX Remix chunking, Iris lighting). */
    private static void drawPortable(String robot, List<Mesh> meshes, dev.mujobots.render.PoseTimeline.Sample sample,
                                     MatrixStack matrices, VertexConsumerProvider providers, int light) {
        var parts=PORTABLE_PARTS.computeIfAbsent(robot,id->portableParts(meshes));
        var colors=PORTABLE_COLORS.computeIfAbsent(robot,id->portableColors(meshes));
        PortableRender.draw(parts, colors, sample, matrices, providers, light);
    }

    private static List<SilhouetteShadow.Part> portableParts(List<Mesh> meshes) {
        return meshes.stream().map(m -> new SilhouetteShadow.Part(m.corners,m.body)).toList();
    }

    private static List<float[]> portableColors(List<Mesh> meshes) {
        return meshes.stream().map(m -> PortableRender.appearance(m.color[0],m.color[1],m.color[2],m.metallic,m.smoothness)).toList();
    }

    @Override public Identifier getTexture(ExhibitEntity entity) { return WHITE; }
}
