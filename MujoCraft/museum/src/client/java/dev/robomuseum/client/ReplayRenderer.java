package dev.robomuseum.client;

import dev.robomuseum.ReplayEntity;
import dev.robomuseum.ReplayLibrary;
import dev.mujobots.client.RobotRenderer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;

/** Uses the exact same original meshes, GPU buffers and material shader as the physical G1. */
public final class ReplayRenderer extends EntityRenderer<ReplayEntity> {
    public ReplayRenderer(EntityRendererFactory.Context context){super(context);shadowRadius=0;}
    @Override public void render(ReplayEntity entity,float yaw,float delta,MatrixStack matrices,VertexConsumerProvider consumers,int light){
        var pose=ReplayLibrary.clip(entity.clipKey()).sample(entity.cursor(delta));
        matrices.push();
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-90));
        matrices.scale(1.6f,1.6f,1.6f);
        matrices.translate(pose.rootX(),pose.rootY(),pose.rootZ());
        RobotRenderer.drawPose("g1",pose,ReplayLibrary::bodyIndex,matrices,light);
        matrices.pop();
        super.render(entity,yaw,delta,matrices,consumers,light);
    }
    @Override public Identifier getTexture(ReplayEntity entity){return Identifier.of("minecraft","textures/misc/white.png");}
}
