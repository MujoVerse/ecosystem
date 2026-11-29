package dev.minearena.gc;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Calls the actual pinned upstream Rust engine through its C ABI. No fake GC or fake timers. */
final class OfficialGameControllerTest {
    @Test void nativeOperationsAfterCloseFailInJavaAndCloseIsIdempotent(){
        var gc=new OfficialGameController(1,1,2,true);
        gc.close();gc.close();
        assertThrows(IllegalStateException.class,()->gc.advance(1));
        assertThrows(IllegalStateException.class,()->gc.advance(0));
        assertThrows(IllegalStateException.class,()->gc.action("ready",0,0,0));
        assertThrows(IllegalStateException.class,()->gc.packet(true));
        assertThrows(IllegalStateException.class,()->gc.state(false));
    }
    @Test void actualOfficialKickoffGoalRestartHalfAndJournalRoundTrip(){
        try(var gc=new OfficialGameController(2,1,2,false)){
            assertEquals(0,gc.state(true).state());
            assertFalse(gc.action("goal",0,0,0),"Goal must be rejected in INITIAL");
            assertTrue(gc.action("ready",0,0,0));assertEquals(1,gc.state(true).state());
            assertTrue(gc.action("set",0,0,0));assertEquals(2,gc.state(true).state());
            assertTrue(gc.action("play",0,0,0));assertEquals(3,gc.state(true).state());
            assertEquals(2,gc.state(false).state(),"Robot packets preserve the official observation delay");
            gc.advance(10001);assertEquals(3,gc.state(false).state());
            assertTrue(gc.action("goal",0,0,0));assertEquals(1,gc.state(true).team(1).score());assertEquals(1,gc.state(true).state());assertEquals(2,gc.state(true).kickingTeam());
            try(var restored=OfficialGameController.restore(gc.save())){
                var a=gc.state(true);var b=restored.state(true);assertEquals(a.state(),b.state());assertEquals(a.secondsRemaining(),b.secondsRemaining());assertEquals(a.teams(),b.teams());
                assertTrue(restored.action("finish",0,0,0));assertTrue(restored.action("half",0,0,0));
                assertFalse(restored.state(true).firstHalf());assertEquals(2,restored.state(true).teams().getFirst().number(),"Team order must mirror actual defended goals after switch");
            }
        }
    }
    @Test void penaltyLifecycleDoesNotAutoClearAndWireFormatsRejectMonitorAsRobotInput(){
        try(var gc=new OfficialGameController(1,1,2,true)){
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            assertTrue(gc.action("penalty",0,1,4));assertEquals(5,gc.state(true).team(1).players().getFirst().penalty(),"Official v20 incapable code must not use old Brain v19 mapping");
            assertFalse(gc.state(false).walkingAllowed(1,1));
            assertThrows(IllegalArgumentException.class,()->GameControlPacket.decode(gc.packet(true),false));
            byte[] data=gc.packet(false);assertEquals(158,data.length);assertEquals(20,GameControlPacket.decode(data,false).version());
            assertThrows(IllegalArgumentException.class,()->GameControlPacket.decode(java.util.Arrays.copyOf(data,159),false));
        }
    }
    @Test void officialSetPlayEnumsRemainSeparateFromWireSetPlay(){
        try(var gc=new OfficialGameController(1,1,2,true)){
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            assertTrue(gc.action("finishplay",0,0,0));
            assertTrue(gc.action("setplay",1,7,0));assertEquals(6,gc.state(true).setPlay());assertTrue(gc.state(true).stopped());
            assertTrue(gc.action("resume",0,0,0));assertFalse(gc.state(true).stopped());
        }
    }
    @Test void sameTeamRestartDuringHiddenKickoffCanBeFinishedBeforeCorner(){
        try(var gc=new OfficialGameController(1,1,2,true)){
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            assertEquals(0,gc.state(true).setPlay(),"Wire0 hides active kickoff");
            assertFalse(gc.action("setplay",0,7,0),"Same-side restart is rejected while kickoff remains active");
            assertTrue(gc.action("finishplay",0,0,0));assertTrue(gc.action("setplay",0,7,0));
            assertTrue(gc.action("resume",0,0,0));
        }
    }

}
