package dev.minepilot.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DriveRequestTrackerTest {
    private final DriveRequestTracker tracker=new DriveRequestTracker();

    @Test void chaseWaitsForItsOwnAppliedAcknowledgement() {
        tracker.begin(7,40,"chase",100);
        assertTrue(tracker.update(7,40,"accepted",39,101));
        assertEquals(DriveRequestTracker.Phase.RECEIVED,tracker.phase());
        assertTrue(tracker.update(7,40,"accepted",43,102));
        assertEquals(DriveRequestTracker.Phase.APPLIED,tracker.phase());
        assertFalse(tracker.pending());
    }
    @Test void heartbeatCannotAcknowledgeAnUnansweredTask() {
        tracker.begin(7,40,"chase",100);
        assertFalse(tracker.update(7,39,"accepted",90,101));
        assertEquals(DriveRequestTracker.Phase.REQUESTING,tracker.phase());
    }
    @Test void rejectedRecoveryDoesNotWaitForPhysicsOrClaimItStarted() {
        tracker.begin(7,40,"recover",100);
        assertTrue(tracker.update(7,40,"recovery_not_fallen",39,101));
        assertEquals(DriveRequestTracker.Phase.REJECTED,tracker.phase());
        assertEquals("recovery_not_fallen",tracker.result());
    }
    @Test void oldResponseCannotReplaceNewTask() {
        tracker.begin(7,40,"shoot",100);
        tracker.begin(7,42,"chase",101);
        assertFalse(tracker.update(7,40,"invalid_shot",41,102));
        assertEquals("chase",tracker.action());
        assertEquals(DriveRequestTracker.Phase.REQUESTING,tracker.phase());
    }
    @Test void sessionChangeInvalidatesPendingRequest() {
        tracker.begin(7,40,"chase",100);
        assertTrue(tracker.update(8,40,"accepted",40,101));
        assertEquals(DriveRequestTracker.Phase.SUPERSEDED,tracker.phase());
    }
    @Test void laterExplicitActionSupersedesPendingTask() {
        tracker.begin(7,40,"chase",100);
        assertTrue(tracker.update(7,42,"accepted",42,101));
        assertEquals(DriveRequestTracker.Phase.SUPERSEDED,tracker.phase());
    }
    @Test void missingResponseTimesOutWithoutClaimingFailureOrSuccess() {
        tracker.begin(7,40,"chase",100);
        assertTrue(tracker.update(7,39,"accepted",90,100+DriveRequestTracker.TIMEOUT_MS));
        assertEquals(DriveRequestTracker.Phase.TIMED_OUT,tracker.phase());
        assertFalse(tracker.update(7,40,"accepted",90,200+DriveRequestTracker.TIMEOUT_MS));
    }
    @Test void receivedButUnappliedRequestAlsoTimesOut() {
        tracker.begin(7,40,"chase",100);
        tracker.update(7,40,"accepted",39,101);
        tracker.update(7,40,"accepted",39,100+DriveRequestTracker.TIMEOUT_MS);
        assertEquals(DriveRequestTracker.Phase.TIMED_OUT,tracker.phase());
    }
    @Test void leavingClearsAllPendingFeedback() {
        tracker.begin(7,40,"chase",100);
        tracker.clear();
        assertEquals(DriveRequestTracker.Phase.IDLE,tracker.phase());
        assertFalse(tracker.update(7,40,"accepted",40,101));
    }
    @Test void applicationIsNotPhysicalCompletion() {
        tracker.begin(7,40,"pose",100);tracker.update(7,40,"accepted",40,101);
        tracker.updateTask(7,40,"active");
        assertEquals("active",tracker.taskState());
    }
    @Test void oldCompletionCannotReplaceNewTask() {
        tracker.updateTask(7,40,"active");tracker.updateTask(7,42,"active");
        assertFalse(tracker.updateTask(7,40,"completed"));assertEquals("active",tracker.taskState());
        assertEquals(42,tracker.taskSequence());
    }
    @Test void cancellationCannotBeResurrectedByLateActiveOrComplete() {
        tracker.updateTask(7,40,"active");tracker.updateTask(7,40,"cancelled");
        assertFalse(tracker.updateTask(7,40,"active"));
        assertFalse(tracker.updateTask(7,40,"completed"));
        assertEquals("cancelled",tracker.taskState());
    }
    @Test void rejectedReplacementPreservesResultOfAcceptedTask() {
        tracker.updateTask(7,40,"active");tracker.begin(7,42,"pose",100);
        tracker.update(7,42,"invalid_target",40,101);
        assertTrue(tracker.updateTask(7,40,"completed"));assertEquals("completed",tracker.taskState());
        assertEquals(DriveRequestTracker.Phase.REJECTED,tracker.phase());
    }
    @Test void oldSessionCompletionCannotReplaceCurrentTask() {
        tracker.updateTask(8,2,"active");
        assertFalse(tracker.updateTask(7,400,"completed"));
        assertEquals("active",tracker.taskState());assertEquals(2,tracker.taskSequence());
    }
    @Test void reachedIsTerminalButDoesNotMeanPhysicallySettled() {
        tracker.updateTask(7,40,"active");
        assertTrue(tracker.updateTask(7,40,"reached"));
        assertFalse(tracker.updateTask(7,40,"completed"));assertEquals("reached",tracker.taskState());
        assertTrue(tracker.updateTask(7,42,"active"));assertEquals("active",tracker.taskState());
    }
    @Test void lateReachedCannotOverwriteAReplacementOrCancellation() {
        tracker.updateTask(7,40,"active");tracker.updateTask(7,42,"active");
        assertFalse(tracker.updateTask(7,40,"reached"));
        tracker.updateTask(7,42,"cancelled");assertFalse(tracker.updateTask(7,42,"reached"));
        assertEquals("cancelled",tracker.taskState());
    }
}
