package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.api.RobotMotionProfiles;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class OfficialGaitTest {
    @Test void actualOfficialOnnxMatchesPinnedTorchSamples()throws Exception {
        for(String robot:new String[]{"k1","t1"}) {
            String root="assets/mujobots/robots/booster_"+robot+"/";
            try(var in=getClass().getResourceAsStream("/"+root+"official/network-parity.json")) {
                Assumptions.assumeTrue(in!=null,"Official gait alternative is not installed");
                var samples=JsonParser.parseString(new String(in.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonArray();
                JsonObject metadata;
                try(var file=getClass().getResourceAsStream("/"+root+"robot.json")) {
                    metadata=JsonParser.parseString(new String(file.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
                }
                var definition=new RobotDefinition("booster_"+robot,"policy",robot,"robots/booster_"+robot+"/",metadata);
                var pack=new PolicyPack(metadata.has("motion")?RobotMotionProfiles.select(definition,"official"):definition);
                assertFalse(pack.spec.cyclic);assertFalse(pack.spec.capabilities.shooting());assertTrue(pack.spec.capabilities.recovery());
                assertEquals(robot.equals("k1")?690:720,pack.spec.observationWidth);
                var inference=PolicyInference.load(pack);
                for(var item:samples) {
                    var sample=item.getAsJsonObject();var obs=sample.getAsJsonArray("observation");float[] input=new float[obs.size()];
                    for(int i=0;i<input.length;i++)input[i]=obs.get(i).getAsFloat();
                    float[] actual=inference.infer(input);var expected=sample.getAsJsonArray("action");
                    assertEquals(expected.size(),actual.length);
                    for(int i=0;i<actual.length;i++)assertEquals(expected.get(i).getAsFloat(),actual[i],3e-4,"Original official "+robot+" action "+i);
                }
            }
        }
    }
}
