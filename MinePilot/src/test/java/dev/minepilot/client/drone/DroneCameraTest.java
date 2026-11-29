package dev.minepilot.client.drone;

import dev.mujobots.render.PoseTimeline;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class DroneCameraTest {
    @Test void onlyFixedLensPreservesRollAcrossTheSamePose() {
        float roll = (float) Math.toRadians(32);
        var frame = sample(new Quaternionf().rotationZ(roll));
        var fpv = DroneCamera.pose(frame, true, 20, 0);
        var gimbal = DroneCamera.pose(frame, false, 20, 0);
        assertEquals(Math.sin(roll), fpv.rotation().transform(new Vector3f(1, 0, 0)).y, 1e-6);
        assertEquals(0, gimbal.rotation().transform(new Vector3f(1, 0, 0)).y, 1e-6);
        assertEquals(fpv.position(), gimbal.position());
    }

    @Test void tiltUpMeansAboveTheHorizonAndNoseFollowsTheVehicleHeading() {
        var frame = sample(new Quaternionf().rotateY((float) Math.PI / 2));
        var fpv = DroneCamera.pose(frame, true, 23, 0);
        assertEquals(90, fpv.yaw(), 1e-4);
        assertEquals(-23, fpv.pitch(), 1e-4);
        assertEquals(2 - .149, fpv.position().x, 1e-5);
        assertEquals(90, DroneCamera.pose(frame, false, 23, 0).yaw(), 1e-4);
    }

    private static PoseTimeline.Sample sample(Quaternionf q) {
        return new PoseTimeline.Sample(25, 25, 25, 0, 2, 6, 10, new float[]{0, 0, 0, q.w, q.x, q.y, q.z});
    }
}
