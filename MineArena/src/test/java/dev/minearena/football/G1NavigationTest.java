package dev.minearena.football;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class G1NavigationTest {
    @Test void stagingPointPreservesTheKickGeometryAcrossHeadings() {
        Vec3d ball=new Vec3d(5,.1,3);
        for(double heading:new double[]{0,Math.PI/2,-Math.PI/2,Math.PI}) {
            Vec3d root=DribbleApproach.stagingPoint(ball,heading,.20,-.15);
            double dx=ball.x-root.x,dz=ball.z-root.z;
            assertEquals(.20,Math.cos(heading)*dx-Math.sin(heading)*dz,1e-12);
            assertEquals(-.15,-Math.sin(heading)*dx-Math.cos(heading)*dz,1e-12);
        }
    }
    @Test void forwardOnlyLibraryNeverReceivesLateralOrReverseCommands() {
        for(Vec3d target:new Vec3d[]{new Vec3d(-1,0,0),new Vec3d(0,0,1),new Vec3d(0,0,-1),new Vec3d(1,0,1)}) {
            double[] command=DribbleApproach.walkTo(Vec3d.ZERO,target,0,0,.22,.04);
            assertTrue(command[0]>=0);assertEquals(0,command[1]);
            assertEquals(0,command[0],"Misaligned targets require turning before forward walking");
        }
    }
    @Test void stagingArrivalStopsWalkingAndFacesTheGoal() {
        double[] command=DribbleApproach.walkTo(Vec3d.ZERO,new Vec3d(.02,0,0),.2,0,.22,.04);
        assertEquals(0,command[0]);assertEquals(0,command[1]);assertTrue(command[2]<0);
    }
}
