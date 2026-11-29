package dev.mujocraft.world;

import net.minecraft.util.math.Box;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TerrainCaptureWindowTest {
    @Test void walkingAndJointMotionInsideTheWindowDoNotResizeTerrain() {
        Box robot=new Box(-11.2,-.1,-7.3,-10.8,1.8,-6.7);
        Box window=TerrainCaptureWindow.around(robot);
        assertTrue(TerrainCaptureWindow.covers(window,robot.offset(.03,.005,.02)));
        assertTrue(TerrainCaptureWindow.covers(window,robot.offset(11,0,7)));
        assertFalse(TerrainCaptureWindow.covers(window,robot.offset(25,0,0)));
        Box next=TerrainCaptureWindow.around(robot.offset(25,0,0));
        assertEquals(window.getLengthX(),next.getLengthX());
        assertEquals(window.getLengthZ(),next.getLengthZ());
    }

    @Test void changedObjectExtentOrARealFallRequestsNewCoverage() {
        Box body=new Box(0,0,0,1,1,1),window=TerrainCaptureWindow.around(body);
        assertFalse(TerrainCaptureWindow.covers(window,body.offset(0,-2,0)));
        assertFalse(TerrainCaptureWindow.covers(window,body.expand(15,0,0)));
    }

    @Test void sharedWindowsCoverCrossingActorsButNeverBridgeAnUncapturedGap() {
        Box left=new Box(-20,-2,-10,2,4,10),right=new Box(-2,-2,-10,20,4,10);
        Box crossed=new Box(12,0,0,13,2,1);
        assertFalse(TerrainCaptureWindow.covers(left,crossed));
        assertTrue(TerrainCaptureWindow.coversAll(java.util.List.of(left,right),java.util.List.of(crossed)));
        assertFalse(TerrainCaptureWindow.coversAll(java.util.List.of(left,right),java.util.List.of(crossed.offset(20,0,0))));
        assertFalse(TerrainCaptureWindow.coversAll(java.util.List.of(left,right),java.util.List.of(crossed.offset(0,-5,0))));
        Box far=new Box(30,-2,-10,40,4,10),gap=new Box(21,0,0,22,2,1);
        assertFalse(TerrainCaptureWindow.coversAll(java.util.List.of(right,far),java.util.List.of(gap)));
    }
}
