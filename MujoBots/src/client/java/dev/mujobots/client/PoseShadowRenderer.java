package dev.mujobots.client;

import dev.mujobots.render.PoseTimeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;

/** The ordinary blob shadow, projected using the same sampled pose as the mesh. */
final class PoseShadowRenderer {
    private static final RenderLayer LAYER=RenderLayer.getEntityShadow(Identifier.of("minecraft","textures/misc/shadow.png"));
    private PoseShadowRenderer() {}

    /** Matrices are translated to the sampled root, without any link/body rotation. */
    static void draw(Entity entity,PoseTimeline.Sample pose,float radius,MatrixStack matrices,VertexConsumerProvider providers) {
        if(entity.isInvisible()||!MinecraftClient.getInstance().options.getEntityShadows().getValue())return;
        var world=entity.getWorld();
        VertexConsumer out=providers.getBuffer(LAYER);
        double cx=pose.rootX(),cy=pose.rootY(),cz=pose.rootZ();
        for(int x=MathHelper.floor(cx-radius);x<=MathHelper.floor(cx+radius);x++) {
            for(int z=MathHelper.floor(cz-radius);z<=MathHelper.floor(cz+radius);z++) {
                for(int y=MathHelper.floor(cy-2);y<=MathHelper.floor(cy);y++) {
                    BlockPos block=new BlockPos(x,y,z);
                    for(var box:world.getBlockState(block).getCollisionShape(world,block).getBoundingBoxes()) {
                        double top=y+box.maxY;
                        if(top>cy+.001)continue;
                        double x0=Math.max(cx-radius,x+box.minX),x1=Math.min(cx+radius,x+box.maxX);
                        double z0=Math.max(cz-radius,z+box.minZ),z1=Math.min(cz+radius,z+box.maxZ);
                        if(x0>=x1||z0>=z1)continue;
                        float opacity=(float)(.55*Math.max(0,1-(cy-top)/2)*world.getLightLevel(block.up())/15.0);
                        if(opacity<=0)continue;
                        float height=(float)(top+.002-cy);
                        vertex(out,matrices.peek(),(float)(x0-cx),height,(float)(z0-cz),radius,opacity);
                        vertex(out,matrices.peek(),(float)(x0-cx),height,(float)(z1-cz),radius,opacity);
                        vertex(out,matrices.peek(),(float)(x1-cx),height,(float)(z1-cz),radius,opacity);
                        vertex(out,matrices.peek(),(float)(x1-cx),height,(float)(z0-cz),radius,opacity);
                    }
                }
            }
        }
    }

    private static void vertex(VertexConsumer out,MatrixStack.Entry matrix,float x,float y,float z,float radius,float opacity) {
        out.vertex(matrix,x,y,z).color(255,255,255,Math.round(255*opacity)).texture(.5f+x/(2*radius),.5f+z/(2*radius))
            .overlay(OverlayTexture.DEFAULT_UV).light(15728880).normal(matrix,0,1,0);
    }
}
