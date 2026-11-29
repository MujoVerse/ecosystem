package dev.mujobots.render;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class PoseTimelineTest {
    private static PhysicsPoseFrame frame(long step, double rootX, float localX) {
        return new PhysicsPoseFrame(step,rootX,0,0,new float[]{localX,0,0,1,0,0,0});
    }

    @Test void rootAndLinkAtTheSameTimeKeepAPlantedFootAtItsWorldPosition() {
        PoseTimeline timeline=new PoseTimeline();
        timeline.add(frame(0,10000000,5));
        timeline.add(frame(10,10000001,4));
        for (double step:new double[]{0,.1,2.5,5,9.9,10}) {
            var pose=timeline.sample(step);
            assertEquals(10000005,pose.rootX()+pose.linkPosition(0)[0],1e-6,
                "Root travel and relative support-foot motion must cancel using one interpolation time");
            assertEquals(step,pose.step());
        }
    }

    @Test void clampsToAvailableFramesAndRestoresTheFirstPoseWithoutAnIdentityRamp() {
        PoseTimeline timeline=new PoseTimeline();
        assertNull(timeline.sample(100));
        timeline.add(new PhysicsPoseFrame(120,42,3,-7,new float[]{1,2,3,0,0,1,0}));
        for (double query:new double[]{-10,120,1000}) {
            var pose=timeline.sample(query);
            assertEquals(120,pose.step()); assertEquals(42,pose.rootX());
            assertArrayEquals(new float[]{1,2,3},pose.linkPosition(0));
            assertEquals(1,Math.abs(pose.rotation(0).y),1e-7);
        }
    }

    @Test void quaternionInterpolationTakesTheShortestHemisphereAndRemainsNormalized() {
        PoseTimeline timeline=new PoseTimeline();
        timeline.add(new PhysicsPoseFrame(0,0,0,0,new float[]{0,0,0,1,0,0,0}));
        float half=(float)Math.sqrt(.5);
        timeline.add(new PhysicsPoseFrame(10,0,0,0,new float[]{0,0,0,-half,0,-half,0}));
        var rotation=timeline.sample(5).rotation(0);
        assertEquals(1,rotation.lengthSquared(),1e-6);
        Vector3f rotated=rotation.transform(new Vector3f(1,0,0));
        assertEquals(half,rotated.x,1e-6); assertEquals(0,rotated.y,1e-6);
        assertEquals(-half,rotated.z,1e-6);
    }

    @Test void frameAndSampleArraysCannotBeMutatedByTheirCallers() {
        float[] links={3,0,0,1,0,0,0};
        PhysicsPoseFrame frame=new PhysicsPoseFrame(10,1,2,3,links);
        links[0]=99; frame.links()[0]=88;
        PoseTimeline timeline=new PoseTimeline(); timeline.add(frame);
        var pose=timeline.sample(10); pose.links()[0]=77;
        assertEquals(3,timeline.sample(10).linkPosition(0)[0]);
        assertThrows(UnsupportedOperationException.class,()->timeline.frames().clear());
    }

    @Test void ignoresOlderFramesDeduplicatesTimestampsAndBoundsTheHistory() {
        PoseTimeline timeline=new PoseTimeline();
        timeline.add(frame(10,1,0)); timeline.add(frame(5,999,0)); timeline.add(frame(10,2,0));
        assertEquals(1,timeline.frames().size()); assertEquals(2,timeline.sample(10).rootX());
        for (long step=15;step<=500;step+=5) timeline.add(frame(step,step,0));
        assertEquals(PoseTimeline.CAPACITY,timeline.frames().size());
        assertEquals(500,timeline.latestStep());
        assertEquals(500-5*(PoseTimeline.CAPACITY-1),timeline.oldestStep());
    }
}
