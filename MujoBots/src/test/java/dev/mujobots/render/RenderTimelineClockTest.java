package dev.mujobots.render;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class RenderTimelineClockTest {
    private static final UUID ROBOT=new UUID(0,1),BALL=new UUID(0,2);
    private static PhysicsPoseFrame frame(long step) {
        return new PhysicsPoseFrame(step,step,0,0,new float[]{0,0,0,1,0,0,0});
    }
    private static PoseTimeline through(long lastStep) {
        PoseTimeline timeline=new PoseTimeline();
        for (long step=0;step<=lastStep;step+=5) timeline.add(frame(step));
        return timeline;
    }
    private static RenderTimelineClock clock(PoseTimeline robot,PoseTimeline ball) {
        RenderTimelineClock clock=new RenderTimelineClock();
        clock.register(ROBOT,robot);clock.register(BALL,ball);clock.acceptClock(100,4);
        return clock;
    }

    @Test void noClockOrUnpopulatedSourceHasNoInventedDisplayPose() {
        RenderTimelineClock clock=new RenderTimelineClock();
        clock.register(ROBOT,new PoseTimeline());
        assertTrue(Double.isNaN(clock.query(10)));assertNull(clock.sample(ROBOT,10));
        clock.acceptClock(100,4);
        assertTrue(Double.isNaN(clock.query(10.1)));assertNull(clock.sample(ROBOT,10.1));
    }

    @Test void convertsServerClockAndAppliesExactlyTwoTicksOfDisplayDelay() {
        RenderTimelineClock clock=clock(through(100),through(100));
        assertEquals(75,clock.query(5),1e-12);
        assertEquals(75,clock.sample(ROBOT,5).step());
        assertEquals(75,clock.sample(BALL,5).step());
    }

    @Test void partialTickRolloverWithoutANewPacketNeverReplaysThePreviousInterval() {
        RenderTimelineClock clock=clock(through(100),through(100));
        double previous=Double.NEGATIVE_INFINITY;
        for (double clientTime:new double[]{5.90,5.99,6,6.01,6.99,7,7.01,8,9}) {
            double selected=clock.query(clientTime);
            assertTrue(selected>=previous,"The old packet endpoints must not replay when partialTick returns to zero");
            assertEquals(selected,clock.sample(ROBOT,clientTime).step());previous=selected;
        }
        assertEquals(100,previous);
    }

    @Test void missingBallPacketsHoldBothObjectsEvenWhenTheRobotHistoryMovesPastTheHeldTime() {
        PoseTimeline robot=through(100),ball=through(100);
        RenderTimelineClock clock=clock(robot,ball);
        assertEquals(90,clock.query(5.6),1e-12);
        for(long step=105;step<=300;step+=5)robot.add(frame(step));
        assertTrue(robot.oldestStep()>90,"Exercise eviction of the held display time from the fast source");
        clock.acceptClock(300,12);
        assertEquals(90,clock.query(13),1e-12);
        assertEquals(90,clock.sample(ROBOT,13).step());
        assertEquals(90,clock.sample(BALL,13).step());
        assertEquals(90,clock.sample(ROBOT,13).rootX());
        for(long step=105;step<=300;step+=5)ball.add(frame(step));
        assertEquals(300,clock.query(14),1e-12);
        assertEquals(clock.sample(ROBOT,14).step(),clock.sample(BALL,14).step());
    }

    @Test void removingAnUnloadedSourceReleasesTheCommonTimeBarrier() {
        PoseTimeline robot=through(100),ball=through(100);
        RenderTimelineClock clock=clock(robot,ball);clock.query(5.6);
        for(long step=105;step<=300;step+=5)robot.add(frame(step));
        clock.acceptClock(300,12);assertEquals(90,clock.query(13));
        clock.remove(BALL);
        assertEquals(277.5,clock.query(13.1),1e-12);
        assertNull(clock.sample(BALL,13.1));
    }

    @Test void everyObjectInOneRenderFrameGetsTheSameSelectedTimeAndClockCorrectionsCannotRewindIt() {
        PoseTimeline robot=through(100),ball=through(100);
        RenderTimelineClock clock=clock(robot,ball);
        double time=5.9,selected=clock.sample(ROBOT,time).step();
        for(long step=105;step<=125;step+=5){robot.add(frame(step));ball.add(frame(step));}
        clock.acceptClock(125,5);
        assertEquals(selected,clock.sample(BALL,time).step(),"A render frame has one shared query despite newly received data");
        assertEquals(selected,clock.query(5.1),"A client-world time correction may hold, never rewind, the displayed scene");
        assertEquals(100,clock.query(6));
    }
}
