package dev.minepilot.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.minepilot.client.DrivePointerGesture.Result.*;

final class DrivePointerGestureTest {
    private final DrivePointerGesture gesture = new DrivePointerGesture();

    @Test void groundClickSubmitsOnReleaseOnly() {
        assertTrue(gesture.begin(0, 20, 30));
        assertTrue(gesture.moving());
        assertEquals(MOVE, gesture.finish(0, 20, 30, true));
        assertEquals(NONE, gesture.finish(0, 20, 30, true));
    }
    @Test void releaseWithoutPressCannotSubmit() {
        assertEquals(NONE, gesture.finish(0, 20, 30, true));
        assertEquals(NONE, gesture.finish(1, 20, 30, true));
    }
    @Test void rightClickDoesNotShootWithoutAnActualDrag() {
        gesture.begin(1, 20, 30);
        assertEquals(TOO_SHORT, gesture.finish(1, 25, 30, true));
    }
    @Test void explicitBallDragCanSubmit() {
        gesture.begin(1, 20, 30);
        assertTrue(gesture.shooting());
        assertEquals(SHOT, gesture.finish(1, 40, 30, true));
    }
    @Test void cancelPreventsResidualReleaseFromSubmitting() {
        gesture.begin(1, 20, 30);
        gesture.cancel();
        assertEquals(NONE, gesture.finish(1, 100, 30, true));
    }
    @Test void commandReleaseBeforeMouseReleaseCancels() {
        gesture.begin(0, 20, 30);
        assertEquals(NONE, gesture.finish(0, 20, 30, false));
    }
    @Test void wrongMouseButtonCannotFinishOrReplaceDraft() {
        gesture.begin(0, 20, 30);
        assertFalse(gesture.begin(1, 20, 30));
        assertEquals(NONE, gesture.finish(1, 100, 30, true));
        assertEquals(MOVE, gesture.finish(0, 20, 30, true));
    }
    @Test void leftDragExpressesPoseNotADifferentPosition() {
        gesture.begin(0,20,30);
        assertEquals(POSE,gesture.finish(0,40,30,true));
    }
    @Test void smallLeftMovementRemainsAPositionClick() {
        gesture.begin(0,20,30);
        assertEquals(MOVE,gesture.finish(0,25,30,true));
    }
    @Test void cancelledPoseCannotSubmitOnRelease() {
        gesture.begin(0,20,30);gesture.cancel();
        assertEquals(NONE,gesture.finish(0,40,30,true));
    }
}
