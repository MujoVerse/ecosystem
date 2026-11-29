package dev.minepilot.control;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DriveArrivalTest {
    private final DriveArrival arrival = new DriveArrival();
    private DriveArrival.Step at(double distance,double speed,double yaw,double yawRate,double time,Double heading) {
        return arrival.update(distance,0,yaw,speed,0,yawRate,time,1.5,heading);
    }
    @Test void enteringRadiusAtSpeedIsNotCompletion() {
        var step=at(.1,1,0,0,0,null);
        assertFalse(step.completed());assertEquals("braking",step.phase());
        assertTrue(step.command().vx()<0);
    }
    @Test void completionRequiresContinuousNativeTimeWindow() {
        assertFalse(at(.1,.05,0,0,0,null).completed());
        assertFalse(at(.1,.05,0,0,.59,null).completed());
        assertTrue(at(.1,.05,0,0,.61,null).completed());
    }
    @Test void repeatedObservationsCannotInventElapsedTime() {
        for(int i=0;i<1000;i++)assertFalse(at(.1,0,0,0,1,null).completed());
    }
    @Test void leavingRadiusResetsStabilityWindow() {
        at(.1,0,0,0,0,null);at(.3,0,0,0,.5,null);
        assertFalse(at(.1,0,0,0,.7,null).completed());
        assertTrue(at(.1,0,0,0,1.31,null).completed());
    }
    @Test void velocitySpikeResetsStabilityWindow() {
        at(.1,0,0,0,0,null);at(.1,.4,0,0,.5,null);
        assertFalse(at(.1,0,0,0,.7,null).completed());
    }
    @Test void poseRequiresHeadingAndLowAngularVelocity() {
        assertEquals("aligning",at(.1,0,0,0,0,Math.PI/2).phase());
        assertFalse(at(.1,0,Math.PI/2,1,1,Math.PI/2).completed());
        at(.1,0,Math.PI/2,0,2,Math.PI/2);
        assertTrue(at(.1,0,Math.PI/2,0,2.61,Math.PI/2).completed());
    }
    @Test void headingWrapUsesShortestTurn() {
        var step=at(.1,0,Math.PI-.02,0,0,-Math.PI+.02);
        assertEquals(.04,step.headingError(),1e-9);
    }
    @Test void nearCorrectionCanReverseAfterOvershootWithoutMinimumSpeedFloor() {
        var step=arrival.update(-.3,0,0,.1,0,0,0,1.5,0.);
        assertTrue(step.command().vx()<0);
        assertEquals(0,step.command().yaw());
    }
    @Test void requestedSpeedBoundsNearCorrection() {
        var step=arrival.update(.8,.5,0,0,0,0,0,.15,0.);
        assertTrue(Math.hypot(step.command().vx(),step.command().vy())<=.1500001);
    }
    @Test void stallReportsOnlyLackOfProgressAndResetsOnProgress() {
        at(4,0,0,0,0,null);
        assertTrue(at(4,0,0,0,5.1,null).stalled());
        assertFalse(at(3.8,0,0,0,5.2,null).stalled());
    }
    @Test void stallDoesNotMislabelFinalAlignment() {
        at(.1,0,0,0,0,1.);
        assertFalse(at(.1,0,0,0,6,1.).stalled());
    }
    @Test void boundedExecutionExpiresAsUnknownNotCompleted() {
        at(4,0,0,0,0,null);
        var step=at(4,0,0,0,60.1,null);
        assertTrue(step.expired());assertFalse(step.completed());
    }
    @Test void ordinaryReachCompletesAtSpeedWithoutClaimingPhysicalStability() {
        var step=new DriveArrival(false).update(.2,0,0,.8,0,.4,1,1.5,null);
        assertTrue(step.completed());assertEquals("reached",step.phase());assertEquals(0,step.stableSeconds());
    }
    @Test void ordinaryReachHasNoMandatoryDwellEvenWhenAlreadyStationary() {
        assertTrue(new DriveArrival(false).update(.1,0,0,0,0,0,0,1.5,null).completed());
    }
    @Test void ordinaryPoseNeedsPositionAndHeadingButNotZeroVelocity() {
        var reach=new DriveArrival(false);
        assertFalse(reach.update(.1,0,0,.5,0,.3,0,1.5,1.).completed());
        var step=reach.update(.1,0,1,.5,0,.3,.01,1.5,1.);
        assertTrue(step.completed());assertEquals(0,step.stableSeconds());
    }
    @Test void precisePoseStillWaitsAfterTheSameReadyObservation() {
        var precise=new DriveArrival(true);
        assertFalse(precise.update(.1,0,1,.5,0,.3,0,1.5,1.).completed());
        assertFalse(precise.update(.1,0,1,0,0,0,.1,1.5,1.).completed());
        assertTrue(precise.update(.1,0,1,0,0,0,.71,1.5,1.).completed());
    }
    @Test void aReplacementStartsWithMovementNotADwellOrZeroCommand() {
        var old=new DriveArrival(true);
        assertFalse(old.update(.1,0,0,.5,0,0,0,1.5,null).completed());
        var replacement=new DriveArrival(false).update(3,0,0,.5,0,0,.002,1.5,null);
        assertTrue(replacement.command().vx()>.5);assertFalse(replacement.completed());
        assertEquals("approaching",replacement.phase());
    }
    @Test void ordinaryApproachDoesNotReuseThePrecisionCreepProfile() {
        var ordinary=new DriveArrival(false).update(.4,0,0,.3,0,0,0,1.5,null);
        var precise=new DriveArrival(true).update(.4,0,0,.3,0,0,0,1.5,null);
        assertTrue(ordinary.command().vx()>.5);
        assertTrue(ordinary.command().vx()>precise.command().vx()*2);
    }
}
