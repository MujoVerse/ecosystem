package dev.mujobots.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.exhibit.ExhibitLibrary;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.util.math.RotationAxis;
import org.joml.Vector3f;

final class CataloguePreview {
    final ExhibitLibrary.Robot robot;
    String clip;
    float yaw = -35;
    float zoom = 1;
    boolean playing = true;
    private final Vector3f center = new Vector3f();
    private float radius = 1;
    private long previous = System.nanoTime();
    private double seconds;
    private boolean available;

    CataloguePreview(RobotDefinition definition) {
        robot = ExhibitLibrary.robots().values().stream().filter(r -> r.id().equals(definition.id())
            || r.visualSource() != null && r.visualSource().id().equals(definition.id())
            || r.name().equalsIgnoreCase(definition.name("en")) || r.nameZh().equals(definition.name("zh")))
            .findFirst().orElse(null);
        if (robot == null) return;
        clip = robot.defaultClip();
        var sample = robot.clip(clip).sample(0);
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY), max = new Vector3f(Float.NEGATIVE_INFINITY);
        var parts=ExhibitRenderer.previewParts(robot);
        available=!parts.isEmpty();
        for (var part : parts) {
            var p = sample.linkPosition(part.body());
            var rotation = sample.rotation(part.body());
            float[] corners = part.corners();
            for (int i = 0; i < corners.length; i += 6) {
                var v = new Vector3f(corners[i], corners[i+1], corners[i+2]).rotate(rotation).add(p[0],p[1],p[2]);
                min.min(v);max.max(v);
            }
        }
        if (Float.isFinite(min.x)) {
            center.set(min).add(max).mul(.5f);
            radius = Math.max(.1f, min.distance(max)*.5f);
        }
    }
    boolean available(){return available;}
    void nextClip() {
        if(robot==null)return;
        var keys=robot.clips().keySet().stream().toList();
        clip=keys.get((keys.indexOf(clip)+1)%keys.size());
        seconds=0;previous=System.nanoTime();
    }
    void render(DrawContext draw,int x,int y,int width,int height) {
        if(!available||width<1||height<1)return;
        var motion=robot.clip(clip);
        long now=System.nanoTime();
        if(playing)seconds+=(now-previous)/1e9;
        previous=now;
        double frame=seconds*motion.fps();
        var sample=motion.sample(frame);
        draw.draw();
        draw.enableScissor(x,y,x+width,y+height);
        var matrices=draw.getMatrices();
        matrices.push();
        matrices.translate(x+width*.5,y+height*.5,150);
        float scale=Math.min(width,height)*.43f*zoom/radius;
        matrices.scale(scale,-scale,scale);
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(12));
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
        matrices.translate(-center.x,-center.y,-center.z);
        DiffuseLighting.enableGuiDepthLighting();
        RenderSystem.enableDepthTest();
        var vertices=MinecraftClient.getInstance().getBufferBuilders().getEntityVertexConsumers();
        ExhibitRenderer.drawPreview(robot,sample,matrices,vertices);
        vertices.draw();
        matrices.pop();
        draw.disableScissor();
        DiffuseLighting.disableGuiDepthLighting();
        RenderSystem.disableDepthTest();
    }
}
