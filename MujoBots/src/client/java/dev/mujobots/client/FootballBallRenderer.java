package dev.mujobots.client;

import dev.mujobots.entity.FootballBallEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;

/** Arena's spherical football texture, rotated by the solved native ball pose. */
public final class FootballBallRenderer extends EntityRenderer<FootballBallEntity> {
    private static final Identifier TEXTURE=Identifier.of("mujobots","textures/football/ball_uv.png");
    private static final int LATITUDES=24, LONGITUDES=48;
    public FootballBallRenderer(EntityRendererFactory.Context context) {super(context);shadowRadius=0;}
    @Override public void render(FootballBallEntity ball,float yaw,float delta,MatrixStack matrices,VertexConsumerProvider providers,int light) {
        var sample=ball.renderSample(delta);
        if(sample==null) return;
        matrices.push();
        matrices.translate(sample.rootX()-MathHelper.lerp(delta,ball.lastRenderX,ball.getX()),
            sample.rootY()-MathHelper.lerp(delta,ball.lastRenderY,ball.getY()),
            sample.rootZ()-MathHelper.lerp(delta,ball.lastRenderZ,ball.getZ()));
        PoseShadowRenderer.draw(ball,sample,.1f,matrices,providers);
        matrices.multiply(sample.rotation(0));
        VertexConsumer out=providers.getBuffer(RenderLayer.getEntitySolid(TEXTURE));
        var transform=matrices.peek();
        for(int lat=0;lat<LATITUDES;lat++) for(int lon=0;lon<LONGITUDES;lon++) {
            float u0=(float)lon/LONGITUDES,u1=(float)(lon+1)/LONGITUDES;
            float v0=1-(float)lat/LATITUDES,v1=1-(float)(lat+1)/LATITUDES;
            vertex(out,transform,u0,v0,light); vertex(out,transform,u0,v1,light);
            vertex(out,transform,u1,v1,light); vertex(out,transform,u1,v0,light);
        }
        matrices.pop();
        super.render(ball,yaw,delta,matrices,providers,light);
    }
    private static void vertex(VertexConsumer out,MatrixStack.Entry transform,float u,float v,int light) {
        double a=Math.PI*(.5-v),p=2*Math.PI*u;
        float x=(float)(Math.cos(a)*Math.cos(p)),y=(float)Math.sin(a),z=(float)(Math.cos(a)*Math.sin(p));
        float radius=(float)FootballBallEntity.RADIUS;
        out.vertex(transform,x*radius,y*radius,z*radius).color(255,255,255,255).texture(u,v)
            .overlay(OverlayTexture.DEFAULT_UV).light(light).normal(transform,x,y,z);
    }
    @Override public Identifier getTexture(FootballBallEntity entity){return TEXTURE;}
}
