package dev.mujobots.controller.t2;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class RecoveryParityTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(RecoveryParityTest.class.getClassLoader().getResource("assets/mujobots/robots/t2/profile.json") != null, "Required robot pack assets are not installed");
    }

    @Test void bothOriginalTorchScriptNetworksMatchExport() throws Exception {
        try(var reader=reader("recovery-network-reference.json")) {
            for(var entry:JsonParser.parseReader(reader).getAsJsonArray()) {
                var sample=entry.getAsJsonObject();
                float[] actual=T2RecoveryPolicy.network(sample.get("variant").getAsString()).predict(values(sample,"observation"));
                double[] expected=values(sample,"action");
                for(int i=0;i<31;i++)assertEquals(expected[i],actual[i],8e-5,"Recovery network action "+i);
            }
        }
    }
    @Test void preparationMappingAndAllRecoveryFramesMatchArenaWithRoundTrip() throws Exception {
        T2RecoveryPolicy policy=null;
        try(var reader=reader("recovery-controller-reference.json")) {
            for(var entry:JsonParser.parseReader(reader).getAsJsonArray()) {
                JsonObject sample=entry.getAsJsonObject();
                if(sample.get("tick").getAsInt()==0) {
                    policy=new T2RecoveryPolicy(T2Pack.instance().defaults);
                    policy.start(values(sample,"initialPosition"),values(sample,"gravity"));
                    assertEquals(sample.get("variant").getAsString(),policy.variant());
                }
                double[] actual=policy.tick(values(sample,"position"),values(sample,"velocity"),values(sample,"gyro"),values(sample,"gravity"));
                assertArrayEquals(values(sample,"target"),actual,8e-4,"Recovery frame "+sample.get("variant")+":"+sample.get("tick"));
                assertEquals(sample.get("finished").getAsBoolean(),policy.finished());
                if(sample.get("tick").getAsInt()==130) {
                    var checkpoint=policy.save();
                    policy=new T2RecoveryPolicy(T2Pack.instance().defaults);policy.restore(checkpoint);
                    assertEquals(checkpoint,policy.save(),"Recovery observation/action/preparation state must round-trip");
                }
            }
        }
    }
    private InputStreamReader reader(String name){return new InputStreamReader(getClass().getResourceAsStream("/"+name),StandardCharsets.UTF_8);}
    private static double[] values(JsonObject sample,String key){return sample.getAsJsonArray(key).asList().stream().mapToDouble(v->v.getAsDouble()).toArray();}
}
