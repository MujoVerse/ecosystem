package dev.mujobots.remote;

import dev.mujobots.api.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RemoteControlsTest {
    private RobotCapabilities caps(boolean recovery){
        return new RobotCapabilities(-1,2,.5,1,-.6,.6,-.2,.4,false,0,0,recovery,false);
    }
    @Test void derivesOnlyActuallySupportedControls(){
        assertTrue(RemoteControls.of(RobotCapabilities.NONE,FootballCapabilities.NONE).isEmpty());
        var ids=RemoteControls.of(caps(true),FootballCapabilities.NONE).stream().map(RemoteControls.Control::id).toList();
        assertEquals(java.util.List.of("forward","lateral","turn","head_yaw","head_pitch","recover"),ids);
        assertFalse(ids.contains("shoot"));
    }
    @Test void independentFootballActionsKeepTheirOwnSpeedEnvelope(){
        var football=new FootballCapabilities(Map.of(FootballAction.PASS,new FootballCapabilities.Speed(.5,3),
            FootballAction.GOALKEEP,new FootballCapabilities.Speed(0,0)));
        var controls=RemoteControls.of(RobotCapabilities.NONE,football);
        assertEquals(2,controls.size());assertEquals("pass",controls.get(0).id());
        assertEquals(.5,controls.get(0).minimum());assertEquals(3,controls.get(0).maximum());
        assertEquals("goalkeep",controls.get(1).id());assertEquals(0,controls.get(1).maximum());
    }
    @Test void normalizesWithinAsymmetricPackLimits(){
        assertEquals(1,RemoteControls.axis(.5,-1,2));
        assertEquals(-.5,RemoteControls.axis(-.5,-1,2));
        assertEquals(0,RemoteControls.axis(-1,0,2));
        assertEquals(.25,RemoteControls.axis(.5,-.5,.5));
    }
    @Test void rejectsNonFiniteOrOutOfRangeIntent(){
        assertTrue(RemoteControls.validInput(1,-1,0,.2,-.2));
        assertFalse(RemoteControls.validInput(1.01,0,0,0,0));
        assertFalse(RemoteControls.validInput(0,0,Double.NaN,0,0));
        assertFalse(RemoteControls.validInput(0,0,0,Double.POSITIVE_INFINITY,0));
    }
}
