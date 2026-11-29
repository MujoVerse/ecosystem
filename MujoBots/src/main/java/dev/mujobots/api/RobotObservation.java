package dev.mujobots.api;
import java.util.UUID;
import net.minecraft.util.math.Vec3d;
/** Same-step server simulation state. This is scene truth, not camera perception. */
public record RobotObservation(UUID robotId,Vec3d rootPosition,double yaw,double localVx,double localVy,
                               double upright,long physicsSteps,long worldSubsteps,double nativeTime,
                               double headYaw,double headPitch,double yawRate,RobotRecoveryStatus recovery,
                               RobotProprioception proprioception) {
    /** Existing controllers without joint sensors retain their source contract. */
    public RobotObservation(UUID robotId,Vec3d rootPosition,double yaw,double localVx,double localVy,
        double upright,long physicsSteps,long worldSubsteps,double nativeTime,
        double headYaw,double headPitch,double yawRate,RobotRecoveryStatus recovery) {
        this(robotId,rootPosition,yaw,localVx,localVy,upright,physicsSteps,worldSubsteps,nativeTime,
            headYaw,headPitch,yawRate,recovery,null);
    }
}
