package dev.minepilot.client;

import dev.minepilot.client.drone.DroneClient;
import dev.mujobots.entity.FootballBallEntity;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;

/** Real Minecraft raycast preview and acknowledged server target, not perception boxes. */
final class DriveMarkers {
    private DriveMarkers(){}
    static void render(WorldRenderContext context){
        var client=MinecraftClient.getInstance();
        if(context.matrixStack()==null||context.consumers()==null||DroneClient.controlling())return;
        var robot=DriveClient.activeRobot(client);
        if(robot==null){
            var target=DriveClient.aimedRobot(client);
            if(target!=null){
                Vec3d camera=context.camera().getPos();
                MatrixStack stack=context.matrixStack();stack.push();stack.translate(-camera.x,-camera.y,-camera.z);
                Vec3d origin=target.getPos().add(0,.5,0);
                var ground=client.world.raycast(new RaycastContext(origin,origin.add(0,-4,0),
                    RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,client.player));
                Vec3d feet=ground.getType()==HitResult.Type.MISS?
                    target.getPos().add(0,-(DriveClient.body(target)==null?0:DriveClient.body(target).standingHeight()),0):ground.getPos();
                ring(context.consumers().getBuffer(RenderLayer.getLines()),stack,
                    feet.add(0,.025,0),.55f,.44f,.94f,.8f);
                stack.pop();
            }
            return;
        }
        if(DriveClient.protectedBody(DriveClient.status(robot)))return;
        MatrixStack stack=context.matrixStack();stack.push();
        Vec3d camera=context.camera().getPos();stack.translate(-camera.x,-camera.y,-camera.z);
        VertexConsumer out=context.consumers().getBuffer(RenderLayer.getLines());
        var body=DriveClient.body(robot);
        var pose=body==null?null:body.renderSample(context.tickCounter().getTickDelta(true));
        Vec3d displayed=pose==null?null:new Vec3d(pose.rootX(),pose.rootY(),pose.rootZ());
        Vec3d preview=DriveClient.commandPointer()?DriveClient.draftTarget():null;
        if(preview!=null){
            ring(out,stack,preview.add(0,.015,0),.28f,.44f,.94f,.80f);
            Double heading=DriveClient.draftHeading();
            if(heading!=null)heading(out,stack,preview.add(0,.025,0),heading,.44f,.94f,.80f);
            if(displayed!=null)dashed(out,stack,new Vec3d(displayed.x,preview.y+.018,displayed.z),preview.add(0,.018,0),.44f,.94f,.80f);
        }
        var s=DriveClient.status(robot);
        if(("CHASE".equals(s.getString("mode"))||"completed".equals(s.getString("taskState"))||"reached".equals(s.getString("taskState")))
            &&s.contains("targetX")&&!"shoot".equals(s.getString("taskKind"))){
            Vec3d target=new Vec3d(s.getDouble("targetX"),s.getDouble("targetY")+.025,s.getDouble("targetZ"));
            ring(out,stack,target,.38f,1f,.72f,.28f);cross(out,stack,target,.2,1f,.72f,.28f);
            ring(out,stack,target,.06f,1f,.72f,.28f);
            if(s.getBoolean("preciseArrival"))box(out,stack,target.add(0,.08,0),.08,1f,.72f,.28f);
            if(s.contains("targetHeading"))heading(out,stack,target,s.getDouble("targetHeading"),1f,.72f,.28f);
            if(displayed!=null)dashed(out,stack,new Vec3d(displayed.x,target.y,displayed.z),target,1f,.72f,.28f);
        }
        var pending=DriveClient.pendingTarget();
        if(pending!=null){
            Vec3d point=pending.point().add(0,.04,0);
            diamond(out,stack,point,.32,.92f,.94f,1f);
            if(pending.heading()!=null)heading(out,stack,point,pending.heading(),.92f,.94f,1f);
            if(pending.ball()!=null&&client.world!=null)
                for(var entity:client.world.getEntities())if(entity instanceof FootballBallEntity ball&&pending.ball().equals(ball.getUuid()))
                    shot(out,stack,ball,pending.point(),pending.speed(),context,.92f,.94f,1f);
        }
        FootballBallEntity activeBall=DriveClient.activeShotBall(robot);
        if(activeBall!=null&&s.contains("targetX"))
            shot(out,stack,activeBall,new Vec3d(s.getDouble("targetX"),s.getDouble("targetY"),s.getDouble("targetZ")),
                s.getDouble("speed"),context,1f,.72f,.28f);
        var rejected=DriveClient.rejectedTarget();
        if(rejected!=null){
            Vec3d p=rejected.point().add(0,.05,0);
            diamond(out,stack,p,.32,1f,.35f,.35f);
            line(out,stack,p.add(-.16,0,-.16),p.add(.16,0,.16),1f,.35f,.35f);
            line(out,stack,p.add(-.16,0,.16),p.add(.16,0,-.16),1f,.35f,.35f);
        }
        FootballBallEntity ball=DriveClient.commandPointer()&&DriveClient.shootAvailable(robot)?DriveClient.draftBall():null;
        if(ball!=null){
            var bs=ball.renderSample(context.tickCounter().getTickDelta(true));
            if(bs!=null){
                Vec3d bp=new Vec3d(bs.rootX(),bs.rootY(),bs.rootZ()).add(0,.02,0);
                // A small vertical square is the world-space counterpart of
                // the HUD football box. The arrow is anchored to this sample,
                // so it follows the same delayed timeline as the robot.
                box(out,stack,bp,.18,.95f,.76f,.28f);
                Vec3d end=DriveClient.groundPreview();
                if(DriveClient.shotDragging()&&end!=null)
                    shot(out,stack,ball,end,DriveClient.shotSpeed(),context,.44f,.94f,.80f);
            }
        }
        stack.pop();
    }
    private static void heading(VertexConsumer out,MatrixStack stack,Vec3d start,double yaw,float r,float g,float b){
        Vec3d dir=new Vec3d(Math.cos(yaw),0,-Math.sin(yaw)),side=new Vec3d(-dir.z,0,dir.x);
        Vec3d tip=start.add(dir.multiply(.9));
        line(out,stack,start,tip,r,g,b);
        line(out,stack,tip,tip.subtract(dir.multiply(.25)).add(side.multiply(.15)),r,g,b);
        line(out,stack,tip,tip.subtract(dir.multiply(.25)).subtract(side.multiply(.15)),r,g,b);
    }
    private static void diamond(VertexConsumer out,MatrixStack stack,Vec3d p,double n,float r,float g,float b){
        Vec3d a=p.add(n,0,0),c=p.add(-n,0,0),bb=p.add(0,0,n),d=p.add(0,0,-n);
        line(out,stack,a,bb,r,g,b);line(out,stack,bb,c,r,g,b);line(out,stack,c,d,r,g,b);line(out,stack,d,a,r,g,b);
    }
    private static void shot(VertexConsumer out,MatrixStack stack,FootballBallEntity ball,Vec3d end,double strength,
                             WorldRenderContext context,float r,float g,float b){
        var sample=ball.renderSample(context.tickCounter().getTickDelta(true));
        if(sample==null)return;
        Vec3d start=new Vec3d(sample.rootX(),sample.rootY(),sample.rootZ()).add(0,.04,0);
        Vec3d offset=new Vec3d(end.x-start.x,0,end.z-start.z);
        if(offset.lengthSquared()<1e-6)return;
        Vec3d dir=offset.normalize(),tip=start.add(dir.multiply(Math.max(.6,Math.min(4,strength*.4))));
        line(out,stack,start,tip,r,g,b);
        Vec3d side=new Vec3d(-dir.z,0,dir.x);
        line(out,stack,tip,tip.subtract(dir.multiply(.32)).add(side.multiply(.12)),r,g,b);
        line(out,stack,tip,tip.subtract(dir.multiply(.32)).subtract(side.multiply(.12)),r,g,b);
    }
    private static void ring(VertexConsumer o,MatrixStack s,Vec3d p,float radius,float r,float g,float b){
        for(int i=0;i<48;i++){double a=i*Math.PI/24,c=(i+1)*Math.PI/24;line(o,s,p.add(Math.cos(a)*radius,0,Math.sin(a)*radius),p.add(Math.cos(c)*radius,0,Math.sin(c)*radius),r,g,b);}
    }
    private static void cross(VertexConsumer o,MatrixStack s,Vec3d p,double n,float r,float g,float b){
        line(o,s,p.add(-n,0,0),p.add(n,0,0),r,g,b);line(o,s,p.add(0,0,-n),p.add(0,0,n),r,g,b);
    }
    private static void box(VertexConsumer o,MatrixStack s,Vec3d p,double n,float r,float g,float b){
        Vec3d a=p.add(-n,-n,-n),bb=p.add(n,-n,-n),c=p.add(n,n,-n),d=p.add(-n,n,-n);
        Vec3d e=p.add(-n,-n,n),f=p.add(n,-n,n),g1=p.add(n,n,n),h=p.add(-n,n,n);
        line(o,s,a,bb,r,g,b);line(o,s,bb,c,r,g,b);line(o,s,c,d,r,g,b);line(o,s,d,a,r,g,b);
        line(o,s,e,f,r,g,b);line(o,s,f,g1,r,g,b);line(o,s,g1,h,r,g,b);line(o,s,h,e,r,g,b);
        line(o,s,a,e,r,g,b);line(o,s,bb,f,r,g,b);line(o,s,c,g1,r,g,b);line(o,s,d,h,r,g,b);
    }
    private static void dashed(VertexConsumer o,MatrixStack s,Vec3d a,Vec3d b,float r,float g,float blue){
        Vec3d d=b.subtract(a);double length=d.length();if(length<.001)return;
        Vec3d unit=d.multiply(1/length);
        for(double at=.4;at<length;at+=.5)line(o,s,a.add(unit.multiply(at)),a.add(unit.multiply(Math.min(length,at+.22))),r,g,blue);
    }
    private static void line(VertexConsumer o,MatrixStack s,Vec3d a,Vec3d b,float r,float g,float blue){
        Vec3d n=b.subtract(a).normalize();
        o.vertex(s.peek(),(float)a.x,(float)a.y,(float)a.z).color(r,g,blue,1).normal(s.peek(),(float)n.x,(float)n.y,(float)n.z);
        o.vertex(s.peek(),(float)b.x,(float)b.y,(float)b.z).color(r,g,blue,1).normal(s.peek(),(float)n.x,(float)n.y,(float)n.z);
    }
}
