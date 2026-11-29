package dev.mujobots.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.mujobots.entity.RobotEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.util.math.RotationAxis;
import org.joml.Vector3f;

/** Actual selected entity pose, not a catalogue replay or a second physics instance. */
final class RemoteRobotPreview {
    private Vector3f center;
    private float radius=1;
    boolean render(DrawContext draw,RobotEntity robot,int x,int y,int width,int height,float delta){
        var pose=robot.renderSample(delta);
        if(pose==null||!robot.packAvailable())return false;
        if(center==null){
            Vector3f min=new Vector3f(Float.POSITIVE_INFINITY),max=new Vector3f(Float.NEGATIVE_INFINITY);
            for(var part:RobotRenderer.shadowParts(robot.robotId(),robot::bodyIndex)){
                if(part.body()<0||part.body()>=pose.linkCount())continue;
                var p=pose.linkPosition(part.body());var q=pose.rotation(part.body());
                var corners=part.corners();
                for(int i=0;i<corners.length;i+=6){
                    var v=new Vector3f(corners[i],corners[i+1],corners[i+2]).rotate(q).add(p[0],p[1],p[2]);min.min(v);max.max(v);
                }
            }
            if(!Float.isFinite(min.x))return false;
            center=new Vector3f(min).add(max).mul(.5f);radius=Math.max(.15f,min.distance(max)*.5f);
        }
        draw.draw();draw.enableScissor(x,y,x+width,y+height);
        var matrices=draw.getMatrices();matrices.push();
        matrices.translate(x+width*.5,y+height*.5,150);
        float scale=Math.min(width,height)*.43f/radius;
        matrices.scale(scale,-scale,scale);
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(12));
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-35));
        matrices.translate(-center.x,-center.y,-center.z);
        DiffuseLighting.enableGuiDepthLighting();RenderSystem.enableDepthTest();
        var vertices=MinecraftClient.getInstance().getBufferBuilders().getEntityVertexConsumers();
        RobotRenderer.drawPreview(robot.robotId(),pose,robot::bodyIndex,matrices,vertices,0xf000f0);vertices.draw();
        matrices.pop();draw.disableScissor();DiffuseLighting.disableGuiDepthLighting();RenderSystem.disableDepthTest();
        return true;
    }
}
