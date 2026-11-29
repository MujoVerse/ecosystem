package dev.minepilot.bridge;

import com.google.gson.JsonObject;
import dev.minepilot.control.DriveMath;
import dev.minepilot.control.GroundTarget;
import dev.mujobots.api.*;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import java.util.concurrent.TimeUnit;

/** Agent commands cross the same admission/rules/recovery boundary as player commands. */
final class AgentDrive implements InterruptibleRobotControlSource {
    private final LocalBridge bridge;
    private final LocalBridge.Session session;
    final Entity body;
    final ControllableRobot robot;
    private DriveMath.Command command=new DriveMath.Command(0,0,0);
    private Vec3d target;
    private java.util.UUID shotBall;
    private double shotHeading,shotSpeed;
    private FootballAction shotAction=FootballAction.SHOOT;
    private int shotFoot;
    private long expires;
    private double headYaw,headPitch;
    private boolean headSet;
    boolean disconnecting;
    AgentDrive(LocalBridge bridge,LocalBridge.Session session,Entity body) {
        this.bridge=bridge;this.session=session;this.body=body;this.robot=(ControllableRobot)body;
    }
    void walk(double vx,double vy,double yaw) {target=null;shotBall=null;command=clamp(new DriveMath.Command(vx,vy,yaw));expires=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500);}
    void stop() {target=null;shotBall=null;command=new DriveMath.Command(0,0,0);expires=0;}
    void shoot(java.util.UUID ball,double heading,double speed) {
        football(new FootballRequest(FootballAction.SHOOT,ball,heading,speed,0));
    }
    void football(FootballRequest request) {
        var range=robot.footballCapabilities().actions().get(request.action());
        if(range==null)throw new LocalBridge.Fault("unsupported","Selected controller has no executable "+request.action()+" skill");
        if(body instanceof dev.mujobots.entity.RobotEntity entity
                &&entity.controller().ballSkill()!=null&&!entity.controller().ballSkill().accepts(request))
            throw new LocalBridge.Fault("unsupported","Selected football provider does not support these request options");
        var ball=request.ball();
        if(!(body.getWorld() instanceof net.minecraft.server.world.ServerWorld world)
            ||!(world.getEntity(ball) instanceof dev.mujobots.entity.FootballBallEntity football)
            ||football.isRemoved()||football.squaredDistanceTo(body)>48*48)
            throw new LocalBridge.Fault("invalid_target","Select an available football within 48 blocks");
        target=null;shotBall=ball;shotHeading=request.worldHeading();shotAction=request.action();shotFoot=request.preferredFoot();
        shotSpeed=range.clamp(request.speed());
        command=new DriveMath.Command(0,0,0);expires=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500);
    }
    void head(double yaw,double pitch) {
        var c=robot.capabilities();
        if(c.maximumHeadYaw()==c.minimumHeadYaw()&&c.maximumHeadPitch()==c.minimumHeadPitch()) throw new LocalBridge.Fault("unsupported","Robot has no head control");
        headYaw=DriveMath.clamp(yaw,c.minimumHeadYaw(),c.maximumHeadYaw());headPitch=DriveMath.clamp(pitch,c.minimumHeadPitch(),c.maximumHeadPitch());headSet=true;
    }
    void chase(Vec3d point) {
        if(!GroundTarget.valid(body,point))throw new LocalBridge.Fault("invalid_target","CHASE needs loaded ground at the robot floor height within 48 blocks");
        shotBall=null;target=point;
    }
    JsonObject command() {return BridgeJson.object("vx",command.vx(),"vy",command.vy(),"yaw",command.yaw(),"expires_ms",500);}
    private DriveMath.Command clamp(DriveMath.Command c) {
        var cap=robot.capabilities();return new DriveMath.Command(DriveMath.clamp(c.vx(),cap.minimumForward(),cap.maximumForward()),
            DriveMath.clamp(c.vy(),-cap.maximumLateral(),cap.maximumLateral()),DriveMath.clamp(c.yaw(),-cap.maximumYawRate(),cap.maximumYawRate()));
    }
    @Override public void beforeStep(RobotControlContext context) {
        var observation=context.observation();bridge.observe(observation);
        if(shotBall!=null) {
            if(System.nanoTime()<=expires&&context.ball(shotBall)!=null
                &&RobotCommandRules.motionAllowed(body.getUuid())&&RobotCommandRules.ballTaskAllowed(body.getUuid())) {
                if(!context.football(new FootballRequest(shotAction,shotBall,shotHeading,shotSpeed,shotFoot))){stop();context.walk(0,0,0);return;}
                if(headSet)context.head(headYaw,headPitch);
                return;
            }
            stop();
        }
        if(target!=null) {
            Vec3d delta=target.subtract(observation.rootPosition());
            if(Math.hypot(delta.x,delta.z)<.25) stop();
            else command=clamp(DriveMath.chase(delta.x,delta.z,observation.yaw(),Math.min(1,robot.capabilities().maximumForward())));
        } else if(System.nanoTime()>expires) command=new DriveMath.Command(0,0,0);
        context.walk(command.vx(),command.vy(),command.yaw());
        if(headSet) context.head(headYaw,headPitch);
    }
    @Override public void afterTick(RobotObservation observation) {bridge.observe(observation);}
    @Override public void released(String reason) {
        stop();session.drives.remove(body.getUuid());bridge.finishTicket(body.getUuid(),disconnecting);
        AgentLabelPayload.publish(body,false);
        bridge.released(session,body.getUuid(),reason);
    }
}
