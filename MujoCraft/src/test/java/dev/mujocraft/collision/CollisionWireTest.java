package dev.mujocraft.collision;

import dev.mujocraft.physics.ColliderGeometry;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class CollisionWireTest {
    private static final double[] POSE = {1,2,3,1,0,0,0,.1,.2,.3,.4,.5,.6};
    @Test void definitionsAndPosesRoundTripSeparately() {
        var geometry = new ColliderGeometry(42, 3, 6, .2, .3, .4, new float[0]);
        var definition = CollisionWire.definition(CollisionWire.definition(new Vec3d(1e7, 70, -1e7), List.of(geometry), POSE));
        assertEquals(42, definition.geometry().getFirst().id());
        assertEquals(new Vec3d(1e7,70,-1e7), definition.anchor());
        assertArrayEquals(POSE, definition.poses(), 1e-7);
        assertArrayEquals(POSE, CollisionWire.poses(CollisionWire.poses(POSE)), 1e-7);
    }
    @Test void malformedFramesAreRejectedBeforeTheyReachCollisionQueries() {
        byte[] valid = CollisionWire.poses(POSE);
        assertThrows(IllegalArgumentException.class, () -> CollisionWire.poses(Arrays.copyOf(valid, valid.length-1)));
        assertThrows(IllegalArgumentException.class, () -> CollisionWire.poses(Arrays.copyOf(valid, valid.length+1)));
        double[] invalid = POSE.clone(); invalid[3] = 0;
        assertThrows(IllegalArgumentException.class, () -> CollisionWire.poses(CollisionWire.poses(invalid)));
        invalid[3] = Double.NaN;
        assertThrows(IllegalArgumentException.class, () -> CollisionWire.poses(invalid));
        assertThrows(IllegalArgumentException.class, () -> CollisionWire.definition(new byte[]{-1,-1,-1,-1}));
    }
    @Test void invalidPlayerIntentIsRejectedWithoutAcceptingGeometryOrMassFromTheClient() {
        assertThrows(IllegalArgumentException.class, () -> new CollisionIntentPayload(0,new Vec3d(Double.NaN,0,0)));
        assertThrows(IllegalArgumentException.class, () -> new CollisionIntentPayload(0,new Vec3d(100,0,0)));
        assertThrows(IllegalArgumentException.class, () -> new CollisionIntentPayload(-1,Vec3d.ZERO));
    }
}
