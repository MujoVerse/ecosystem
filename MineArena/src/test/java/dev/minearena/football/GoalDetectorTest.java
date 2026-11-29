package dev.minearena.football;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GoalDetectorTest {
    private GoalDetector.Crossing cross(Vec3d from,Vec3d to) {return GoalDetector.crossing(from,to,11,1,0,0,3,1.5,.1);}

    @Test void interpolatesWholeBallAfterTheActualOneBlockLine() {
        var result=cross(new Vec3d(11.59,.09963,.2),new Vec3d(11.61,.09963,.3));
        assertNotNull(result); assertEquals(11.6,result.center().x,1e-12); assertEquals(.25,result.center().z,1e-12);
        assertEquals(.5,result.fraction(),1e-10);
        assertNull(cross(new Vec3d(11.4,.1,0),new Vec3d(11.55,.1,0)),"Center over the line is not whole-ball clearance");
    }
    @Test void rejectsAnAlreadyBehindBallReverseCrossingAndWholeBallOutsideMouth() {
        assertNull(cross(new Vec3d(11.7,.1,0),new Vec3d(11.8,.1,0)));
        assertNull(cross(new Vec3d(11.7,.1,0),new Vec3d(11.5,.1,0)));
        assertNull(cross(new Vec3d(11.5,.1,1.45),new Vec3d(11.7,.1,1.45)));
        assertNull(cross(new Vec3d(11.5,1.45,0),new Vec3d(11.7,1.45,0)));
        assertNull(cross(new Vec3d(11.5,.08,0),new Vec3d(11.7,.08,0)));
    }
}
