package dev.minepilot.client.drone;

import dev.mujobots.drone.DroneModel;
import dev.mujobots.render.PoseTimeline;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

final class DroneCamera {
    record Pose(Vec3d position, Quaternionf rotation, float yaw, float pitch) {}

    private DroneCamera() {}

    static float yaw(Vector3f forward, float fallback) {
        return Math.hypot(forward.x, forward.z) < 1e-4 ? fallback
            : (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
    }

    static Pose pose(PoseTimeline.Sample sample, boolean fpv, float tilt, float previousYaw) {
        Quaternionf body = sample.rotation(0);
        Vec3d mount = DroneModel.CAMERA_OFFSET;
        Vector3f lens = body.transform(new Vector3f((float) mount.x, (float) mount.y, (float) mount.z));
        Vec3d position = new Vec3d(sample.rootX() + lens.x, sample.rootY() + lens.y, sample.rootZ() + lens.z);
        float heading = yaw(body.transform(new Vector3f(0, 0, -1)), previousYaw);
        float radians = (float) Math.toRadians(tilt);
        Quaternionf rotation = fpv ? body.rotateX(radians)
            : new Quaternionf().rotationYXZ((float) Math.PI - (float) Math.toRadians(heading), radians, 0);
        var forward = rotation.transform(new Vector3f(0, 0, -1));
        return new Pose(position, rotation, yaw(forward, heading),
            (float) Math.toDegrees(Math.atan2(-forward.y, Math.hypot(forward.x, forward.z))));
    }
}
