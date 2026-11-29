package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class PolicyContractTest {
    private JsonObject fixture()throws Exception {
        try(var input=getClass().getResourceAsStream("/policy-spec.json")) {
            return JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    @Test void orderedTermsImuOffsetAndHistoryRestore()throws Exception {
        var spec=new PolicySpec(fixture());assertEquals(36,spec.observationWidth);
        var builder=new PolicyObservation(spec);
        double[] root={0,0,.35,1,0,0,0,0,0,0,0,0,2};
        var context=builder.context(root,new double[]{.1,-.2},new double[]{.3,-.4},new float[2],new double[]{.5,0,0});
        float[] first=builder.build(context);
        assertArrayEquals(new float[]{-.4f,.2f,0},Arrays.copyOf(first,3));
        assertArrayEquals(Arrays.copyOf(first,18),Arrays.copyOfRange(first,18,36));
        var restored=new PolicyObservation(spec);restored.restore(builder.save());
        var next=builder.context(root,new double[]{.2,.3},new double[]{.5,.6},new float[]{1,-1},new double[3]);
        assertArrayEquals(builder.build(next),restored.build(next));
        assertEquals(builder.save(),restored.save());
    }
    @Test void historyBeforeFirstInferenceRestores()throws Exception {
        var spec=new PolicySpec(fixture());var original=new PolicyObservation(spec);var restored=new PolicyObservation(spec);
        restored.restore(original.save());
        var context=original.context(new double[]{0,0,.35,1,0,0,0,0,0,0,0,0,0},spec.defaults,new double[2],new float[2],new double[3]);
        assertArrayEquals(original.build(context),restored.build(context));
    }
    @Test void nonIdentityFloat32ImuMatchesPythonBitForBit()throws Exception {
        JsonObject values;
        try(var input=getClass().getResourceAsStream("/policy-imu-parity.json")) {
            values=JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
        }
        var data=fixture();var obs=data.getAsJsonObject("observation");obs.addProperty("state_dtype","float32");
        obs.getAsJsonObject("imu").add("quaternion",values.get("imu"));
        var builder=new PolicyObservation(new PolicySpec(data));
        double[] previous=PolicySpec.numbers(values.get("last_action"),2);float[] last={(float)previous[0],(float)previous[1]};
        float[] actual=builder.build(builder.context(PolicySpec.numbers(values.get("root"),13),
            PolicySpec.numbers(values.get("q"),2),PolicySpec.numbers(values.get("dq"),2),last,
            PolicySpec.numbers(values.get("command"),3)));
        double[] expected=PolicySpec.numbers(values.get("expected_frame"),18);
        for(int i=0;i<actual.length;i++)assertEquals((float)expected[i%18],actual[i],"IMU float32 element "+i);
    }
    @Test void incompatibleHistoryIsRejectedAtRestoreNotFirstTick()throws Exception {
        var builder=new PolicyObservation(new PolicySpec(fixture()));
        var saved=builder.save();var values=new net.minecraft.nbt.NbtList();values.add(net.minecraft.nbt.NbtFloat.of(1));
        saved.put("frames",values);
        assertThrows(IllegalArgumentException.class,()->builder.restore(saved));
    }
    @Test void modelFileListMustIncludeMjcf()throws Exception {
        var data=fixture();data.add("model_files",new JsonArray());
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(data));
    }
    @Test void jointSelectorOnlyBelongsToJointTerms()throws Exception {
        var data=fixture();data.getAsJsonObject("observation").getAsJsonArray("terms").get(0).getAsJsonObject()
            .add("joints",JsonParser.parseString("[\"left\"]"));
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(data));
    }
    @Test void invalidCadenceAndUnknownTermsAreRejected()throws Exception {
        var cadence=fixture();cadence.addProperty("control_dt",.003);
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(cadence));
        var invalid=fixture();invalid.getAsJsonObject("observation").getAsJsonArray("terms").get(0).getAsJsonObject().addProperty("term","unregistered");
        assertThrows(IllegalArgumentException.class,()->new PolicySpec(invalid));
    }
}
