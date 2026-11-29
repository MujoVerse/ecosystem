package dev.mujobots.robot;

import org.junit.jupiter.api.Test;
import dev.mujobots.api.BallSkill;
import dev.mujobots.api.BallSkills;
import dev.mujobots.testing.FixtureBallSkill;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Optional semantic actions follow the installed pack's capabilities. */
final class OptionalPolicyTest {
    @Test void absentProviderDoesNotOfferAnAction() {
        assertTrue(new BallSkills(List.of()).provider("fixture_robot").isEmpty());
    }
    @Test void providerIsKeyedByRobotAndCreatesIndependentSkills() {
        var registry=new BallSkills(List.of(new FixtureBallSkill.Provider("fixture_robot")));
        assertTrue(registry.provider("other_robot").isEmpty());
        var provider=registry.provider("fixture_robot").orElseThrow();
        var definition=new dev.mujobots.api.RobotDefinition("fixture_robot","fixture:kind","fixture","robots/fixture_robot/",new com.google.gson.JsonObject());
        assertNotSame(provider.create(definition),provider.create(definition));
    }
    @Test void duplicateRobotProvidersAreRejected() {
        assertThrows(IllegalArgumentException.class,()->new BallSkills(List.of(
            new FixtureBallSkill.Provider("fixture_robot"),new FixtureBallSkill.Provider("fixture_robot"))));
    }
    @Test void lifecycleUsesHandoffDimensionsAndOpaqueState() {
        var skill=new FixtureBallSkill();
        double[] targets={.1,.2,.3,.4,.5};
        var handoff=new BallSkill.Handoff(4,targets);
        targets[0]=99;
        skill.begin(handoff);
        handoff.targets()[0]=99;
        assertArrayEquals(new double[]{.1,.2,.3,.4,.5},skill.targets());
        skill.command(.2,-.1,true,.7,3,2);
        assertArrayEquals(new double[]{.2,-.1,1,.7,3,2},skill.command());
        assertEquals(5,skill.substep(new double[5],new double[5],new double[]{1,0,0,0},new double[3]).length);
        assertEquals(5,skill.lastAction().length);
        assertEquals("FIXTURE_BALL",skill.modeLabel());
        assertEquals(1,skill.policySteps());
        var restored=new FixtureBallSkill();restored.restore(skill.save());
        assertEquals(skill.save(),restored.save());
        restored.stop();
        assertTrue(restored.stopped());
        assertEquals(4,restored.countdown());
        assertArrayEquals(skill.targets(),restored.targets());
    }
}
