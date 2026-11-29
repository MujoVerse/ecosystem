package dev.minepilot.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.minepilot.client.DriveInteractionState.Transition.*;

final class DriveInteractionStateTest {
    private final DriveInteractionState state = new DriveInteractionState();

    private void arm() { state.update(false, 0, true, false); }

    @Test void heldCommandAtAcquisitionCannotOpenPointer() {
        assertEquals(NONE, state.update(true, 0, true, false).transition());
        arm();
        assertEquals(OPEN_POINTER, state.update(true, 0, true, false).transition());
    }
    @Test void pointerRemainsOpenAcrossTaskModeChanges() {
        arm();
        state.update(true, 0, true, false);
        assertEquals(NONE, state.update(true, 0, false, false).transition());
        assertTrue(state.pointerOpen());
        assertEquals(NONE, state.update(true, 0, true, false).transition());
        assertTrue(state.pointerOpen());
    }
    @Test void releasingCommandClosesPointerWithoutTakingOverTask() {
        arm();
        state.update(true, 0, false, false);
        assertEquals(CLOSE_POINTER, state.update(false, 0, false, false).transition());
        assertFalse(state.pointerOpen());
    }
    @Test void freshDirectionAtomicallyTakesOverAutomaticTask() {
        arm();
        var decision = state.update(false, 1 | 16, false, false);
        assertEquals(TAKEOVER, decision.transition());
        assertEquals(17, decision.keys());
        assertEquals(17, state.update(false, 17, true, false).keys());
    }
    @Test void modifiersAloneDoNotTakeOver() {
        arm();
        assertEquals(NONE, state.update(false, 16 | 32, false, false).transition());
    }
    @Test void directionCancelsPointerAndRequiresCommandRelease() {
        arm();
        state.update(true, 0, false, false);
        assertEquals(TAKEOVER, state.update(true, 1, false, false).transition());
        assertFalse(state.pointerOpen());
        assertEquals(NONE, state.update(true, 0, true, false).transition());
        assertFalse(state.pointerOpen());
        state.update(false, 0, true, false);
        assertEquals(OPEN_POINTER, state.update(true, 0, true, false).transition());
    }
    @Test void enteringPointerDoesNotTakeOverFromAlreadyHeldMovement() {
        arm();
        state.update(false, 1, true, false);
        assertEquals(OPEN_POINTER, state.update(true, 1, true, false).transition());
        assertEquals(NONE, state.update(true, 1, false, false).transition());
        assertEquals(0, state.update(true, 1, false, false).keys());
    }
    @Test void submittedTaskIgnoresHeldMovementUntilReleased() {
        arm();
        state.suppressMovement(1);
        assertEquals(NONE, state.update(false, 1, false, false).transition());
        state.update(false, 0, false, false);
        assertEquals(TAKEOVER, state.update(false, 1, false, false).transition());
    }
    @Test void focusLossCannotResumeHeldKeysOrPointer() {
        arm();
        state.update(true, 0, false, false);
        state.block();
        var held = state.update(true, 1, true, false);
        assertEquals(NONE, held.transition());
        assertEquals(0, held.keys());
        state.update(false, 0, true, false);
        assertEquals(OPEN_POINTER, state.update(true, 0, true, false).transition());
    }
    @Test void recoveryClosesPointerAndDoesNotQueueHeldMovement() {
        arm();
        state.update(true, 0, false, false);
        assertEquals(CLOSE_POINTER, state.update(true, 1, false, true).transition());
        assertEquals(NONE, state.update(true, 1, false, false).transition());
        assertFalse(state.pointerOpen());
        state.update(false, 0, false, false);
        assertEquals(TAKEOVER, state.update(false, 1, false, false).transition());
    }
    @Test void aNewDirectionWhileAnotherIsHeldCanTakeOver() {
        arm();
        state.update(false, 1, true, false);
        assertEquals(TAKEOVER, state.update(false, 1 | 4, false, false).transition());
    }
    @Test void directionCanBeDetectedBeforeMouseReleaseInTheSameTick() {
        arm();
        state.update(true, 0, false, false);
        assertTrue(state.freshMovement(1));
        assertEquals(TAKEOVER, state.update(true, 1, false, false).transition());
        assertFalse(state.freshMovement(1));
    }
    @Test void toggleSurvivesReleaseAndClosesOnNextPress() {
        state.update(false,0,true,false,true);
        assertEquals(OPEN_POINTER,state.update(true,0,true,false,true).transition());
        assertEquals(NONE,state.update(true,0,true,false,true).transition());
        assertEquals(NONE,state.update(false,0,false,false,true).transition());
        assertTrue(state.pointerOpen());
        assertEquals(CLOSE_POINTER,state.update(true,0,false,false,true).transition());
        assertEquals(NONE,state.update(true,0,false,false,true).transition());
    }
    @Test void toggleTakeoverRequiresReleaseThenNewPress() {
        state.update(false,0,true,false,true);
        state.update(true,0,true,false,true);
        assertEquals(TAKEOVER,state.update(true,1,false,false,true).transition());
        assertEquals(NONE,state.update(true,0,true,false,true).transition());
        state.update(false,0,true,false,true);
        assertEquals(OPEN_POINTER,state.update(true,0,true,false,true).transition());
    }
    @Test void protectionCannotLeaveToggleLatchedOrQueueMovement() {
        state.update(false,0,true,false,true);state.update(true,0,true,false,true);
        state.update(false,0,false,false,true);
        assertEquals(CLOSE_POINTER,state.update(false,1,false,true,true).transition());
        assertEquals(NONE,state.update(false,1,false,false,true).transition());
        assertFalse(state.pointerOpen());
    }
    @Test void blockCancelsToggleAndHeldCommandCannotReopen() {
        state.update(false,0,true,false,true);state.update(true,0,true,false,true);
        state.block();
        assertEquals(NONE,state.update(true,1,false,false,true).transition());
        assertFalse(state.pointerOpen());
    }
}
