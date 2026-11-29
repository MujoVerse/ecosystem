package dev.mujobots.api;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MotionFootballApiTest {
    private RobotDefinition robot() {
        return new RobotDefinition("fixture","policy","fixture","robots/fixture/",JsonParser.parseString("""
            {"policy":"policy.json","mjcf":"model.xml","joints":{"profile":"policy.json","names":"joints"},
             "visual":{"file":"visuals.json"},"motion":{"default":"bhuman","profiles":[
             {"id":"bhuman","policy":"policy.json"},{"id":"official","policy":"official/policy.json","football_provider":"vendor"}]}}
            """).getAsJsonObject());
    }
    @Test void profilesShareIdentityAndPhysicalAssetsWithoutMutatingMetadata() {
        var base=robot();var selected=RobotMotionProfiles.select(base,"official");
        assertEquals(base.id(),selected.id());assertEquals(base.root(),selected.root());assertEquals(base.packId(),selected.packId());
        for(String field:List.of("mjcf","visual"))assertEquals(base.data().get(field),selected.data().get(field));
        assertEquals("policy.json",base.string("policy",""));assertEquals("official/policy.json",selected.string("policy",""));
        assertEquals("official/policy.json",selected.data().getAsJsonObject("joints").get("profile").getAsString());
        assertEquals("vendor",selected.string("football_provider",""));
        assertEquals("bhuman",RobotMotionProfiles.select(base,"").string("motion_profile",""));
        assertThrows(IllegalArgumentException.class,()->RobotMotionProfiles.select(base,"absent"));
    }
    @Test void profilesRejectDuplicateIdsUnsafePathsAndMissingDefaults() {
        for(String invalid:List.of(
            "{\"default\":\"absent\",\"profiles\":[]}",
            "{\"default\":\"x\",\"profiles\":[{\"id\":\"x\",\"policy\":\"../x\"}]}",
            "{\"default\":\"x\",\"profiles\":[{\"id\":\"x\",\"policy\":\"policy.json\"},{\"id\":\"x\",\"policy\":\"other.json\"}]}",
            "{\"default\":\"x\",\"profiles\":[{\"id\":\"x\",\"policy\":\"other.json\"}]}")) {
            var robot=robot();robot.data().add("motion",JsonParser.parseString(invalid));
            assertThrows(IllegalArgumentException.class,()->RobotMotionProfiles.profiles(robot));
        }
    }
    private record Provider(String robotId,String id,String profile) implements BallSkillProvider {
        @Override public BallSkill create(RobotDefinition definition){throw new AssertionError("Discovery must not create a skill");}
        @Override public boolean supports(RobotDefinition definition){return BallSkillProvider.super.supports(definition)&&definition.string("motion_profile","").equals(profile);}
    }
    @Test void providersAreExplicitlySelectedPerRobotAndMotionContract() {
        var official=new Provider("fixture","vendor","official");
        var bhuman=new Provider("fixture","default","bhuman");
        var registry=new BallSkills(List.of(official,bhuman,new Provider("other","vendor","official")));
        assertSame(official,registry.provider(RobotMotionProfiles.select(robot(),"official")).orElseThrow());
        assertSame(bhuman,registry.provider(RobotMotionProfiles.select(robot(),"bhuman")).orElseThrow());
        assertEquals(2,registry.providers("fixture").size());assertTrue(registry.provider("missing").isEmpty());
        var wrong=RobotMotionProfiles.select(robot(),"official");wrong.data().addProperty("football_provider","default");
        assertTrue(registry.provider(wrong).isEmpty(),"An incompatible provider is never an implicit fallback");
        var absent=RobotMotionProfiles.select(robot(),"official");absent.data().addProperty("football_provider","missing");
        var embedded=new RobotCapabilities(0,1,1,1,0,0,0,0,true,1,4);
        assertFalse(registry.capabilities(absent,embedded).supports(FootballAction.SHOOT),"An absent explicitly named provider cannot silently use the embedded model");
        assertThrows(IllegalArgumentException.class,()->new BallSkills(List.of(official,official)));
    }
    @Test void typedFootballRequestsAndCapabilitiesRejectInvalidValues() {
        UUID ball=UUID.randomUUID();
        for(double invalid:new double[]{Double.NaN,Double.POSITIVE_INFINITY,-1})
            assertThrows(IllegalArgumentException.class,()->new FootballRequest(FootballAction.PASS,ball,0,invalid,0));
        assertThrows(IllegalArgumentException.class,()->new FootballRequest(FootballAction.KICK,ball,Double.NaN,1,0));
        assertThrows(IllegalArgumentException.class,()->new FootballRequest(FootballAction.KICK,ball,0,1,3));
        assertThrows(IllegalArgumentException.class,()->new FootballCapabilities.Speed(3,2));
        var actions=new HashMap<FootballAction,FootballCapabilities.Speed>();actions.put(FootballAction.PASS,new FootballCapabilities.Speed(1,4));
        var caps=new FootballCapabilities(actions);actions.clear();
        assertTrue(caps.supports(FootballAction.PASS));assertFalse(caps.supports(FootballAction.SHOOT));
        assertFalse(RobotCapabilities.NONE.withFootball(caps).shooting());
        assertThrows(UnsupportedOperationException.class,()->caps.actions().clear());
    }
    @Test void legacyContextDoesNotSilentlyTreatPassOrGoalkeepingAsShoot() {
        int[] shots={0};
        var context=new RobotControlContext(null,id->null,v->{},v->{},(id,heading,speed)->shots[0]++);
        assertFalse(context.football(new FootballRequest(FootballAction.PASS,UUID.randomUUID(),0,2,0)));
        assertFalse(context.football(new FootballRequest(FootballAction.GOALKEEP,UUID.randomUUID(),0,0,0)));
        assertTrue(context.football(new FootballRequest(FootballAction.SHOOT,UUID.randomUUID(),0,2,0)));
        assertEquals(1,shots[0]);
    }
}
