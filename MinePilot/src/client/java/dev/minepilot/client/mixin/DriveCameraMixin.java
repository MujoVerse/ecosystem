package dev.minepilot.client.mixin;

import dev.minepilot.client.DriveClient;
import dev.minepilot.client.drone.DroneClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class DriveCameraMixin {
    @Shadow private boolean thirdPerson;
    @Shadow protected abstract void setPos(double x,double y,double z);
    @Shadow protected abstract void setRotation(float yaw,float pitch);
    @Shadow protected abstract void moveBy(float forward,float up,float sideways);
    @Shadow private float clipToSpace(float distance){throw new AssertionError();}
    @Inject(method="update",at=@At("TAIL"))
    private void mujobots$camera(BlockView area,Entity focused,boolean third,boolean inverse,float delta,CallbackInfo ci){
        MinecraftClient client=MinecraftClient.getInstance();
        if(focused!=client.player)return;
        if(DroneClient.controlling()){
            if(DroneClient.applyCamera((Camera)(Object)this,delta,this::setRotation,pos->setPos(pos.x,pos.y,pos.z)))
                thirdPerson=true;
            return;
        }
        var robot=DriveClient.activeRobot(client);
        var body=robot==null?null:DriveClient.body(robot);
        if(body==null)return;
        var sample=body.renderSample(delta);if(sample==null)return;
        int head=body.bodyIndex(body.viewBody());if(head<0)return;
        double[] offset=body.viewOffset();
        float[] relative=sample.linkPosition(head);
        var eye=sample.rotation(head).transform(new org.joml.Vector3f((float)offset[0],(float)offset[1],(float)offset[2]));
        Vec3d position=new Vec3d(sample.rootX()+relative[0]+eye.x,sample.rootY()+relative[1]+eye.y,sample.rootZ()+relative[2]+eye.z);
        var forward=sample.rotation(head).transform(new org.joml.Vector3f(1,0,0));
        // Without a head joint the requested look direction is applied to the view only.
        boolean virtualHead=!DriveClient.headAvailable(robot);
        double heading=Math.atan2(-forward.z,forward.x)+(virtualHead?DriveClient.headYaw():0);
        float yaw=(float)Math.toDegrees(-heading)-90;
        float pitch=(float)Math.toDegrees(Math.atan2(-forward.y,Math.hypot(forward.x,forward.z))+(virtualHead?DriveClient.headPitch():0));
        pitch=Math.max(-90,Math.min(90,pitch));
        if(third&&inverse){yaw+=180;pitch=-pitch;}
        setRotation(yaw,pitch);setPos(position.x,position.y,position.z);
        if(third)moveBy(-clipToSpace(4),0,0);
    }
}
