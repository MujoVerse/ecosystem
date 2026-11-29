package dev.minearena.gc;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ChampionGameControllerTest {
    @Test void actualRobotPacketMapsToProtocolEnumsAndKeepsObservationDelay() {
        try(var gc=new OfficialGameController(3,1,2,false,1)) {
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            var json=ChampionGameController.json(gc.state(false));
            assertEquals("MIDDLE",json.get("competitionType").getAsString());assertEquals(19,json.get("version").getAsInt());assertEquals("SET",json.get("state").getAsString());
            assertEquals(20,json.getAsJsonArray("teams").get(0).getAsJsonObject().getAsJsonArray("players").size());
            gc.advance(10001);assertEquals("PLAYING",ChampionGameController.json(gc.state(false)).get("state").getAsString());
            assertTrue(gc.action("penalty",0,2,4));
            var p=ChampionGameController.json(gc.state(false)).getAsJsonArray("teams").get(0).getAsJsonObject().getAsJsonArray("players").get(1).getAsJsonObject();
            assertEquals("INCAPABLE_ROBOT",p.get("penalty").getAsString());assertEquals(5,p.get("sourcePenalty").getAsInt());
        }
    }
    @Test void v19AndV20PenaltyTablesAreDistinctAndRemainRestrictive() {
        assertEquals("INCAPABLE_ROBOT",ChampionGameController.penalty(19,4));
        assertEquals("INCAPABLE_ROBOT",ChampionGameController.penalty(20,5));
        assertEquals("MOTION_IN_SET",ChampionGameController.penalty(20,3));
        assertEquals("PICKED_UP",ChampionGameController.penalty(20,11));
        assertEquals("SUBSTITUTE",ChampionGameController.penalty(19,11));
        assertEquals("SUBSTITUTE",ChampionGameController.penalty(20,13));
    }
    @Test void reachingZeroNeedsTheOfficialRefereeFinishAction() {
        try(var gc=new OfficialGameController(3,1,2,true,1)) {
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            for(int second=0;second<601;second++)gc.advance(1000);
            assertTrue(gc.state(true).secondsRemaining()<=0);
            assertEquals(3,gc.state(true).state(),"The native clock alone does not finish a half");
            assertTrue(gc.action("finish",0,0,0));assertEquals(4,gc.state(true).state());
        }
    }
}
