package dev.mujobots.remote;

import org.junit.jupiter.api.Test;
import static dev.mujobots.remote.RemoteDepthProjection.*;
import static org.junit.jupiter.api.Assertions.*;

final class RemoteDepthProjectionTest {
    @Test void raysAreCenteredAndPreserveCameraAxisDepth() {
        var center=ray(WIDTH/2,HEIGHT/2);
        assertEquals(1,center.x);
        assertEquals(0,center.y);
        assertEquals(0,center.z);
        var topLeft=ray(0,0);
        var bottomRight=ray(WIDTH-1,HEIGHT-1);
        assertTrue(topLeft.y>0&&topLeft.z<0);
        assertEquals(topLeft.y,-bottomRight.y);
        assertEquals(topLeft.z,-bottomRight.z);
        assertEquals(4,topLeft.multiply(4).x);
    }

    @Test void depthUsesTheWholeRangeWithASeparateMissCode() {
        assertEquals(0,encode(0));
        assertEquals(0,encode(Double.NaN));
        assertEquals(0,encode(FAR+.01));
        assertEquals(1,encode(NEAR));
        assertEquals(255,encode(FAR));
        assertEquals(4,metres(encode(4)),.025);
    }
}
