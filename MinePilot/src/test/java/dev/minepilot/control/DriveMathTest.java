package dev.minepilot.control;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
final class DriveMathTest {
    @Test void manualUsesMinecraftSprintSneakAndNormalizesBeforeLateralClamp() {
        assertEquals(1.5,DriveMath.manual(DrivePayload.FORWARD,0).vx(),1e-12);
        assertEquals(3,DriveMath.manual(DrivePayload.FORWARD|DrivePayload.SPRINT,0).vx(),1e-12);
        assertEquals(.5,DriveMath.manual(DrivePayload.FORWARD|DrivePayload.SPRINT|DrivePayload.SNEAK,0).vx(),1e-12);
        var diagonal=DriveMath.manual(DrivePayload.FORWARD|DrivePayload.LEFT|DrivePayload.SPRINT,0);
        assertEquals(3/Math.sqrt(2),diagonal.vx(),1e-12);assertEquals(1,diagonal.vy(),1e-12);
        assertEquals(0,DriveMath.manual(DrivePayload.FORWARD|DrivePayload.BACK,0).vx(),1e-12);
    }
    @Test void bodyTurnIsContinuousAtOriginalArenaDeadzoneAndSaturates() {
        assertEquals(0,DriveMath.bodyTurn(.35),1e-12);assertEquals(0,DriveMath.bodyTurn(-.35),1e-12);
        assertEquals(.15,DriveMath.bodyTurn(.4),1e-12);assertEquals(-.15,DriveMath.bodyTurn(-.4),1e-12);
        assertEquals(1.5,DriveMath.bodyTurn(1.2));assertEquals(-1.5,DriveMath.bodyTurn(-1.2));
    }
    @Test void chaseUsesNativeRobotFrameSlowsAndStopsAtArrival() {
        var forward=DriveMath.chase(2,0,0,1.5);assertEquals(1.5,forward.vx());assertEquals(0,forward.vy(),1e-12);
        var turned=DriveMath.chase(0,-2,Math.PI/2,1.5);assertEquals(1.5,turned.vx(),1e-12);assertEquals(0,turned.vy(),1e-12);
        var near=DriveMath.chase(.3,0,0,1.5);assertTrue(near.vx()<forward.vx());assertTrue(near.vx()>.1);
        var arrived=DriveMath.chase(.2,.1,0,1.5);assertEquals(new DriveMath.Command(0,0,0),arrived);
        assertTrue(DriveMath.chase(-2,0,0,3).vx()<=1e-12);
    }
}
