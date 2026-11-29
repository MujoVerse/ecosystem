package dev.minearena.football;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

final class G1DribbleNavigationTest {
    @Test void firstApproachDoesNotUseThePostTouchCatchSpeed() {
        var p=DribbleApproach.Parameters.defaults();var ball=new Vec3d(.75,.1,-p.dribbleLateral());
        var approach=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,0,DribbleApproach.RecoveryStage.APPROACH,0,false,false);
        var catchUp=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,0,DribbleApproach.RecoveryStage.APPROACH,0,false,true);
        assertEquals(p.dribbleSpeed(),approach.command()[0],1e-12);
        assertTrue(catchUp.command()[0]>approach.command()[0]);
    }
    @Test void goalSteeringKeepsProgressTowardTheGoalWhileTheBallIsNearby() {
        var settings=DribbleApproach.Parameters.defaults().json();settings.addProperty("dribbleSteering","goal");
        var p=new com.google.gson.Gson().fromJson(settings,DribbleApproach.Parameters.class);
        var nearby=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.4,.1,.2),.1,0,p,false,false,0);
        assertFalse(nearby.recovering());assertTrue(nearby.command()[0]>0);
        assertEquals(-.2,nearby.command()[2],1e-12);
        var lost=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.4,.1,1),.1,0,p,false,false,0);
        assertTrue(lost.recovering());
    }
    @Test void goalDirectionMustNotHideAMisalignedFootChannel() {
        var settings=DribbleApproach.Parameters.defaults().json();settings.addProperty("dribbleLateral",-.13);
        var p=new com.google.gson.Gson().fromJson(settings,DribbleApproach.Parameters.class);
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.03,.1,.24),-.55,.1,p,false,false,0);
        assertFalse(steering.recovering());assertFalse(steering.turning());
        assertTrue(steering.command()[0]>0);assertTrue(steering.command()[0]<p.dribbleSpeed());
        assertTrue(steering.command()[2]<0,"Turn toward the real ball lane even outside a goal-heading clamp");
    }
    @Test void aFootChannelFacingAwayFromTheGoalNeedsRepositioning() {
        var settings=DribbleApproach.Parameters.defaults().json();settings.addProperty("dribbleLateral",-.13);
        var p=new com.google.gson.Gson().fromJson(settings,DribbleApproach.Parameters.class);
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.1,.1,.25),0,1,p,false,false,0);
        assertTrue(steering.recovering());assertEquals(0,steering.command()[0]);
    }
    @Test void footLaneTurningFinishesBeforeWalkingResumes() {
        var p=DribbleApproach.Parameters.defaults();var ball=new Vec3d(.1,.1,.25);
        var start=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,0);
        assertTrue(start.turning());assertEquals(0,start.command()[0]);assertTrue(start.command()[2]<0);
        var correcting=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,-.59,0,p,false,false,0,start.stage(),start.clearanceSide(),start.turning());
        assertTrue(correcting.turning());assertEquals(0,correcting.command()[0]);
        var aligned=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,-.74,0,p,false,false,0,correcting.stage(),correcting.clearanceSide(),correcting.turning());
        assertFalse(aligned.turning());assertTrue(aligned.command()[0]>0);
    }
    @Test void smallFootLaneCorrectionsKeepMovingAtAReducedSpeed() {
        var p=DribbleApproach.Parameters.defaults();var ball=new Vec3d(.4,.1,0);
        var correcting=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,0);
        double alignedHeading=-Math.asin(p.dribbleLateral()/.4);
        var aligned=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,alignedHeading,0,p,false,false,0);
        assertFalse(correcting.turning());assertTrue(correcting.command()[0]>0);
        assertTrue(correcting.command()[0]<aligned.command()[0]);assertTrue(correcting.command()[2]>0);
    }
    @Test void nearbyBallStillRequestsAForwardContactStep() {
        double[] command=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.1,.1,.08),0,0,DribbleApproach.Parameters.defaults(),false,false,0).command();
        assertTrue(command[0]>0,"A ball near the feet must not deadlock the dribble into standing");
        assertEquals(0,command[1],"An aligned ball should keep the forward contact gait");
    }
    @Test void recoveryStaysActiveUntilTheBallPlacementIsReached() {
        var p=DribbleApproach.Parameters.defaults();
        var first=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.2,.1,.08),0,0,p,false,false,0);
        assertTrue(first.recovering());assertEquals(0,first.command()[0]);
        assertTrue(first.command()[1]>0,"Clear the ball sideways before using the backward reference");
        var incomplete=continueRecovery(new Vec3d(.1,.1,.08),0,0,first);
        assertTrue(incomplete.recovering(),"A local-coordinate threshold crossing must not end recovery prematurely");
        var reached=continueRecovery(new Vec3d(.42,.1,.08),0,0,incomplete);
        assertFalse(reached.recovering());assertTrue(reached.command()[0]>0);
        assertEquals(0,reached.clearanceSide());
    }
    @Test void clearanceSideStaysLatchedWhenTheBallCrossesTheCenterline() {
        var first=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.2,.1,.08),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        var crossed=continueRecovery(new Vec3d(-.2,.1,-.01),0,0,first);
        assertEquals(DribbleApproach.RecoveryStage.CLEAR_SIDE,crossed.stage());
        assertEquals(first.clearanceSide(),crossed.clearanceSide());
        assertEquals(0,crossed.command()[0]);assertTrue(crossed.command()[1]>0);
    }
    @Test void recoveryClearsThenMovesBehindThenAlignsBeforeApproaching() {
        var first=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.2,.1,.08),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        var cleared=continueRecovery(new Vec3d(-.2,.1,.46),0,0,first);
        assertEquals(DribbleApproach.RecoveryStage.MOVE_BEHIND,cleared.stage());
        assertTrue(cleared.command()[0]<0);assertEquals(0,cleared.command()[1]);
        var behind=continueRecovery(new Vec3d(.61,.1,.46),0,0,cleared);
        assertEquals(DribbleApproach.RecoveryStage.APPROACH,behind.stage());
        assertEquals(0,behind.command()[0]);assertTrue(behind.command()[1]<0);
        var aligned=continueRecovery(new Vec3d(.61,.1,.09),0,0,behind);
        assertTrue(aligned.command()[0]>0);assertEquals(0,aligned.command()[1]);
        var closing=continueRecovery(new Vec3d(.54,.1,.08),0,0,aligned);
        assertEquals(DribbleApproach.RecoveryStage.APPROACH,closing.stage());
        assertTrue(closing.command()[0]>0,"After lateral alignment the gap must close below .55 without retreating again");
        var reached=continueRecovery(new Vec3d(.42,.1,.08),0,0,closing);
        assertFalse(reached.recovering());assertTrue(reached.command()[0]>0);
    }
    @Test void lateralApproachRestoresASafeGapBeforeCrossingBack() {
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.50,.1,.46),0,0,DribbleApproach.Parameters.defaults(),true,true,0,DribbleApproach.RecoveryStage.APPROACH,1);
        assertEquals(DribbleApproach.RecoveryStage.MOVE_BEHIND,steering.stage());
        assertTrue(steering.command()[0]<0);assertEquals(0,steering.command()[1]);
    }
    @Test void alreadyClearedBallSkipsTheSideClearanceLeg() {
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.2,.1,.40),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(DribbleApproach.RecoveryStage.MOVE_BEHIND,steering.stage());
        assertTrue(steering.command()[0]<0);assertEquals(0,steering.command()[1]);
    }
    @Test void forwardBallStartsWithApproachInsteadOfAnOutsideDetour() {
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.7,.1,.46),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(DribbleApproach.RecoveryStage.APPROACH,steering.stage());
        assertEquals(0,steering.command()[0]);assertTrue(steering.command()[1]<0);
    }
    @Test void diagonalPlacementCompletesLateralCorrectionBeforeChangingGait() {
        var first=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.20,0,-.20),0,0,.2,.04,false);
        assertEquals(0,first.command()[0]);assertTrue(first.command()[1]>0);
        var nearlyThere=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.20,0,-.03),0,0,.2,.04,first.sideways());
        assertEquals(0,nearlyThere.command()[0]);assertTrue(nearlyThere.command()[1]>0);
        var reached=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.20,0,-.01),0,0,.2,.04,nearlyThere.sideways());
        assertTrue(reached.command()[0]>0);assertEquals(0,reached.command()[1]);
    }
    @Test void recoveryExitTracksConfiguredFollowDistance() {
        var settings=DribbleApproach.Parameters.defaults().json();settings.addProperty("dribbleFollowDistance",.25);
        var p=new com.google.gson.Gson().fromJson(settings,DribbleApproach.Parameters.class);
        var reached=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.25,.1,.08),0,0,p,true,false,0);
        assertFalse(reached.recovering());
    }
    @Test void deepBallIsTouchedSoftlyWithoutSlowingTheEntireStride() {
        var p=DribbleApproach.Parameters.defaults();var ball=new Vec3d(.20,.1,.08);
        double touch=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,.30).command()[0];
        double between=DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,0,0,p,false,false,.70).command()[0];
        assertTrue(touch>0);assertTrue(touch<between);
        double catchUp=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.7,.1,.08),0,0,p,false,false,.70).command()[0];
        assertTrue(catchUp>between);
    }
    @Test void bodyYawSwayDoesNotChangeTheWorldPlacementAxis() {
        var straight=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.6,0,0),0,0,.2,.04,false);
        var sway=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.6,0,0),.1,0,.2,.04,false);
        assertTrue(straight.command()[0]>0);assertTrue(sway.command()[0]>0);assertEquals(0,sway.command()[1]);
    }
    @Test void largeHeadingErrorTurnsBeforeAnyTranslation() {
        var pose=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(.6,0,-.2),.4,0,.2,.04,false);
        assertEquals(0,pose.command()[0]);assertEquals(0,pose.command()[1]);assertTrue(pose.command()[2]<0);
        var recovery=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(-.2,.1,.08),.4,0,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(0,recovery.command()[0]);assertEquals(0,recovery.command()[1]);assertTrue(recovery.command()[2]<0);
    }
    @Test void rotatedGoalUsesTheCorrectBodyCardinalAxes() {
        double heading=Math.PI/2;
        var side=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.08,.1,.2),heading,heading,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(DribbleApproach.RecoveryStage.CLEAR_SIDE,side.stage());
        assertEquals(0,side.command()[0]);assertTrue(side.command()[1]>0);
        var behind=continueRecovery(new Vec3d(.46,.1,.2),heading,heading,side);
        assertEquals(DribbleApproach.RecoveryStage.MOVE_BEHIND,behind.stage());
        assertTrue(behind.command()[0]<0);assertEquals(0,behind.command()[1]);
        var pose=DribbleApproach.poseCommand(Vec3d.ZERO,new Vec3d(0,0,-.6),heading+.1,heading,.2,.04,false);
        assertTrue(pose.command()[0]>0);assertEquals(0,pose.command()[1]);
    }
    @Test void dribbleHeadingAimsTheConfiguredFootChannelAtTheBall() {
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.4,.1,0),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(2*Math.asin(.08/.4),steering.command()[2],1e-9,"A centered ball requires a left turn to meet the right-foot lane");
    }
    @Test void aBallAlreadyInTheFootChannelNeedsNoTurn() {
        var steering=DribbleApproach.dribbleCommand(Vec3d.ZERO,new Vec3d(.4,.1,.08),0,0,DribbleApproach.Parameters.defaults(),false,false,0);
        assertEquals(0,steering.command()[2],1e-9);
    }
    @Test void recoveryRouteSurvivesSaveAndRestoreAndOldSavesDefaultSafely() {
        var p=DribbleApproach.Parameters.defaults();
        NbtCompound saved=new NbtCompound();
        saved.putLong("center",0);saved.putUuid("ballId",UUID.randomUUID());saved.putUuid("runId",UUID.randomUUID());
        saved.putString("parameters",p.json().toString());saved.putString("state","DRIBBLE");
        saved.put("dribble",new DribbleEvidence(p.controlDistance(),p.controlSpeed(),p.controlContactGap()).save());
        saved.putBoolean("dribbleRecovering",true);saved.putString("dribbleRecoveryStage","MOVE_BEHIND");saved.putInt("dribbleClearanceSide",-1);
        NbtCompound restored=DribbleApproach.restore(saved).save();
        assertEquals("MOVE_BEHIND",restored.getString("dribbleRecoveryStage"));assertEquals(-1,restored.getInt("dribbleClearanceSide"));
        assertEquals(restored,DribbleApproach.restore(restored).save());
        saved.remove("dribbleRecoveryStage");saved.remove("dribbleClearanceSide");
        NbtCompound migrated=DribbleApproach.restore(saved).save();
        assertEquals("APPROACH",migrated.getString("dribbleRecoveryStage"));assertEquals(0,migrated.getInt("dribbleClearanceSide"));
    }
    private static DribbleApproach.DribbleSteering continueRecovery(Vec3d ball,double yaw,double heading,DribbleApproach.DribbleSteering previous) {
        return DribbleApproach.dribbleCommand(Vec3d.ZERO,ball,yaw,heading,DribbleApproach.Parameters.defaults(),previous.recovering(),previous.sideways(),0,previous.stage(),previous.clearanceSide());
    }
}
