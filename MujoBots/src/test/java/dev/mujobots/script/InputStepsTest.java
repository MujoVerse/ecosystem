package dev.mujobots.script;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class InputStepsTest {
    @Test void keysParseAndHoldAcrossScheduledTicksWithStableEdges() {
        var json=JsonParser.parseString("""
            [{"tick":81,"key":"key.forward","down":false},
             {"tick":1,"key":"key.forward","down":true},
             {"tick":1,"key":"key.sprint","down":true},
             {"tick":20,"key":"key.forward","down":true},
             {"tick":81,"key":"key.sprint","down":false},
             {"tick":82,"key":"key.minepilot.takeover","down":true}]
            """).getAsJsonArray();
        var steps=new StepScheduler<>(json.asList(),s->s.getAsJsonObject().get("tick").getAsInt());
        var held=new InputSteps.HeldKeys();var events=new ArrayList<String>();
        for(int tick=1;tick<=82;tick++) {
            final int now=tick;com.google.gson.JsonElement step;
            while((step=steps.poll(tick))!=null)held.apply(InputSteps.Key.parse(step.getAsJsonObject()),(key,down)->events.add(now+":"+key+":"+down));
        }
        assertEquals(List.of("1:key.forward:true","1:key.sprint:true","81:key.forward:false","81:key.sprint:false","82:key.minepilot.takeover:true"),events);
        held.releaseAll((key,down)->events.add("cleanup:"+key+":"+down));
        held.releaseAll((key,down)->fail("Already released"));
        assertEquals("cleanup:key.minepilot.takeover:false",events.getLast());
    }
    @Test void malformedKeyDoesNotBecomeAStuckKeyOnFailure() {
        assertThrows(IllegalArgumentException.class,()->InputSteps.Key.parse(JsonParser.parseString("{\"key\":\"key.forward\"}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class,()->InputSteps.Key.parse(JsonParser.parseString("{\"key\":\"key.forward\",\"down\":\"true\"}").getAsJsonObject()));
        var held=new InputSteps.HeldKeys();
        assertThrows(IllegalArgumentException.class,()->held.apply(new InputSteps.Key("unknown",true),(k,d)->{throw new IllegalArgumentException(k);}));
        held.releaseAll((k,d)->fail("Failed press was not held"));
    }
    @Test void targetLookEasesOverDurationAndUnwrapsYaw() {
        var look=InputSteps.Look.parse(JsonParser.parseString("{\"yaw\":-170,\"pitch\":20,\"duration\":2}"),new InputSteps.Angles(170,0));
        assertEquals(new InputSteps.Angles(170,0),look.sample(0));
        assertEquals(new InputSteps.Angles(180,10),look.sample(1));
        assertEquals(new InputSteps.Angles(190,20),look.sample(2));
        assertEquals(look.sample(2),look.sample(3));
    }
    @Test void keyframesAreContinuousAndCanBeginFromCurrentLook() {
        var look=InputSteps.Look.parse(JsonParser.parseString("[{\"t\":1,\"yaw\":90,\"pitch\":10},{\"t\":2,\"yaw\":120,\"pitch\":30}]"),new InputSteps.Angles(0,0));
        assertEquals(new InputSteps.Angles(45,5),look.sample(.5));
        assertEquals(new InputSteps.Angles(90,10),look.sample(1));
        assertEquals(new InputSteps.Angles(105,20),look.sample(1.5));
        assertThrows(IllegalArgumentException.class,()->InputSteps.Look.parse(JsonParser.parseString("[{\"t\":1,\"yaw\":0,\"pitch\":0},{\"t\":1,\"yaw\":5,\"pitch\":0}]"),new InputSteps.Angles(0,0)));
    }
    @Test void lookSchedulingKeepsTheLastEndpointAliveAfterFinalStep() {
        var look=InputSteps.Look.parse(JsonParser.parseString("{\"relative\":true,\"yaw\":30,\"pitch\":10,\"duration\":2}"),new InputSteps.Angles(-90,5));
        assertEquals(new InputSteps.Angles(-90,5),look.sample(0));
        assertEquals(new InputSteps.Angles(-75,10),look.sample(20/20.0));
        assertEquals(new InputSteps.Angles(-60,15),look.sample(40/20.0));
        assertEquals(2,look.duration());
    }
    @Test void relativeLookClampsItsFinalPitchBeforeEasing() {
        var look=InputSteps.Look.parse(JsonParser.parseString("{\"relative\":true,\"yaw\":0,\"pitch\":20,\"duration\":2}"),new InputSteps.Angles(0,80));
        assertEquals(new InputSteps.Angles(0,85),look.sample(1));
        assertEquals(new InputSteps.Angles(0,90),look.sample(2));
    }
}
