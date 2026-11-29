package dev.minearena;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MatchUiPolicyTest {
    @Test void acceptsOnlyBoundedSemanticActions(){
        assertTrue(MatchUiPolicy.valid("create","t2",5,0,0));
        assertFalse(MatchUiPolicy.valid("create","t2",6,0,0));
        assertFalse(MatchUiPolicy.valid("create","t2 @a",1,0,0));
        assertFalse(MatchUiPolicy.valid("create","t2",0,0,0));
        assertFalse(MatchUiPolicy.valid("op","",0,0,0));
        assertFalse(MatchUiPolicy.valid("ready","t2",0,0,0));
    }
    @Test void boundsSlotAndControllerSelection(){
        assertTrue(MatchUiPolicy.valid("slot","",20,2,2));
        assertFalse(MatchUiPolicy.valid("slot","",21,2,2));
        assertFalse(MatchUiPolicy.valid("slot","",1,0,0));
        assertFalse(MatchUiPolicy.valid("slot","",1,1,3));
        assertFalse(MatchUiPolicy.valid("clear","",0,0,1));
    }
    @Test void suggestsOnlyTheNextOfficialPhase(){
        assertEquals("ready",MatchUiPolicy.next("INITIAL",false));
        assertEquals("set",MatchUiPolicy.next("READY",false));
        assertEquals("play",MatchUiPolicy.next("SET",false));
        assertEquals("",MatchUiPolicy.next("PLAYING",false));
        assertEquals("resume",MatchUiPolicy.next("PLAYING",true));
        assertEquals("",MatchUiPolicy.next("FINISHED",false));
    }
}
