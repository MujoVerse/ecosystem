package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.BallSkill;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class CyclicPolicyTest {
    private JsonObject data()throws Exception {
        try(var input=getClass().getResourceAsStream("/cyclic-policy-spec.json")) {
            return JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    private CyclicPolicy motion(JsonObject data) {
        var policy=new CyclicPolicy(new PolicySpec(data));policy.trace(true);
        policy.initialize(obs->new float[]{.2f,-.1f,.1f},obs->new float[]{.4f,-.5f,.2f});return policy;
    }
    private void step(CyclicPolicy policy){policy.substep(new double[]{.1,-.2},new double[2],new double[]{1,0,0,0},new double[3]);}
    @Test void modelSwitchPreservesPhaseTargetsHistoryAndCadence()throws Exception {
        var policy=motion(data());policy.walk(new double[]{.5,0,0});step(policy);
        var before=policy.save();policy.begin(new BallSkill.Handoff(policy.countdown(),policy.targets()));
        assertEquals(before.getFloat("phase"),policy.save().getFloat("phase"));
        assertEquals(before.get("history"),policy.save().get("history"));
        policy.command(.6,.1,true,0,3,0);
        for(int i=0;i<10;i++)step(policy);
        assertTrue(policy.kicking());assertEquals(1,policy.policySteps());
        assertTrue(((Number)policy.lastCheckpoint().get("phase")).doubleValue()>0);
        assertEquals(.1f,((Number)policy.lastCheckpoint().get("raw_frequency")).floatValue());
        var state=policy.save();var restored=motion(data());restored.restore(state);
        assertEquals(state,restored.save());
        policy.stop();restored.stop();
        for(int i=0;i<10;i++){step(policy);step(restored);}
        assertEquals(policy.save(),restored.save());assertFalse(policy.kicking());
    }
    @Test void sourceHeadingBoundaryHistorySeedAndBodyVelocityFilter()throws Exception {
        var policy=motion(data());policy.begin(new BallSkill.Handoff(0,policy.targets()));
        policy.command(.6,.1,true,Math.PI,3,0);
        policy.substep(new double[]{.1,-.2},new double[]{10,0},new double[]{1,0,0,0},new double[]{.3,.4,.5});
        assertEquals(-1f,policy.lastObservation()[8]);
        var state=policy.save();var history=state.getList("history",net.minecraft.nbt.NbtElement.DOUBLE_TYPE);
        assertEquals(0,history.getDouble(3));assertEquals(.3f,history.getDouble(9*12+3));
        assertEquals((float)Math.toRadians(100),((float[])policy.checkpoint().get("filtered_velocity"))[0]);
    }
    @Test void ownBallActionTransformAndImuAreApplied()throws Exception {
        var data=data();data.getAsJsonObject("observation").add("imu",JsonParser.parseString("{\"quaternion\":[0,1,0,0]}"));
        var action=data.getAsJsonObject("ball_skill").getAsJsonObject("action");action.addProperty("scale",.25);action.addProperty("filter",.5);
        var policy=motion(data);policy.begin(new BallSkill.Handoff(0,policy.targets()));policy.command(.5,0,true,0,3,0);step(policy);
        assertEquals(1f,policy.lastObservation()[2]);assertEquals(.15,policy.targets()[0],1e-7);assertEquals(-.2625,policy.targets()[1],1e-7);
    }
    @Test void savedScalarsAndTargetsMustBeRepresentable()throws Exception {
        var policy=motion(data());step(policy);var saved=policy.save();saved.putFloat("phase",Float.NaN);
        assertThrows(IllegalArgumentException.class,()->motion(data()).restore(saved));
        var target=policy.save();target.getList("targets",net.minecraft.nbt.NbtElement.DOUBLE_TYPE).set(0,net.minecraft.nbt.NbtDouble.of(1e300));
        assertThrows(IllegalArgumentException.class,()->motion(data()).restore(target));
    }
    @Test void shootApproachesOnlyOutsideTheModelEnvelopeAndStopsOnRelease()throws Exception {
        var data=data();data.getAsJsonObject("ball_skill").add("approach",JsonParser.parseString("{\"speed\":0.5,\"turn_gain\":1.6,\"turn_before_angle\":0.7}"));
        var policy=motion(data);policy.begin(new BallSkill.Handoff(0,policy.targets()));
        policy.command(2.1,0,true,0,3,0);assertArrayEquals(new double[]{.5,0,0},policy.approachCommand());
        policy.command(0,2.1,true,0,3,0);assertArrayEquals(new double[]{0,0,1},policy.approachCommand());
        policy.command(.5,0,true,0,3,0);assertArrayEquals(new double[3],policy.approachCommand());
        policy.command(2.1,0,false,0,3,0);assertArrayEquals(new double[3],policy.approachCommand());
        policy.command(2.1,0,true,0,3,0);policy.stop();assertArrayEquals(new double[3],policy.approachCommand());
    }
    @Test void fractionalDimensionsHistoryAndWrongBallDtypesAreRejected()throws Exception {
        var history=data();history.getAsJsonObject("observation").getAsJsonObject("phase").addProperty("history",10.5);
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(history));
        var dtype=data();dtype.getAsJsonObject("ball_skill").getAsJsonObject("model").addProperty("input_dtype","float64");
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(dtype));
        var dimension=data();dimension.getAsJsonObject("ball_skill").getAsJsonObject("model").getAsJsonArray("input_shape").set(1,new JsonPrimitive(29.5));
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(dimension));
    }
}
