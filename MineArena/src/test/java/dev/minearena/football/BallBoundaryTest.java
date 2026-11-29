package dev.minearena.football;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
final class BallBoundaryTest {
    @Test void cornerDiagonalUsesFirstCrossingNotEndpointPriority(){
        var goalFirst=BallBoundary.first(new Vec3d(11.5,.1,7.0),new Vec3d(12,.1,8),Vec3d.ZERO,22,14,1,.1);
        assertNotNull(goalFirst);assertFalse(goalFirst.touchLine());assertEquals(.2,goalFirst.fraction(),1e-12);
        var touchFirst=BallBoundary.first(new Vec3d(11,.1,7.5),new Vec3d(12,.1,8),Vec3d.ZERO,22,14,1,.1);
        assertNotNull(touchFirst);assertTrue(touchFirst.touchLine());assertEquals(.2,touchFirst.fraction(),1e-12);
        var mirrored=BallBoundary.first(new Vec3d(-11.5,.1,-7),new Vec3d(-12,.1,-8),Vec3d.ZERO,22,14,1,.1);
        assertNotNull(mirrored);assertFalse(mirrored.touchLine());
    }
}
