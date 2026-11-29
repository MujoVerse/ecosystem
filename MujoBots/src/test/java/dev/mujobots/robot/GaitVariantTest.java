package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GaitVariantTest {
    @Test void installedAlternativesBindCapabilitiesAndRecoveryToTheirActualModels()throws Exception {
        Assumptions.assumeTrue(System.getenv("MUJOBOTS_GAIT_EVIDENCE")!=null,"Explicit gait acceptance task only");
        for(String robot:new String[]{"k1","t1"}) {
            String root="/assets/mujobots/robots/booster_"+robot+"/";
            JsonObject policy,metadata;
            try(var in=getClass().getResourceAsStream(root+"policy.json");var data=getClass().getResourceAsStream(root+"robot.json")) {
                assertNotNull(in);assertNotNull(data);
                policy=JsonParser.parseString(new String(in.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
                metadata=JsonParser.parseString(new String(data.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
            }
            var spec=new PolicySpec(policy);var gait=policy.getAsJsonObject("gait");assertNotNull(gait);
            boolean bhuman=gait.get("provider").getAsString().equals("bhuman");
            assertEquals(bhuman,spec.cyclic);assertEquals(bhuman,spec.capabilities.shooting());assertTrue(spec.capabilities.recovery());
            assertTrue(metadata.getAsJsonObject("name").get("en").getAsString().contains(bhuman?"B-Human":"Official"));
            var recovery=BoosterRecoveryPolicy.load(spec,name->{
                try(var stream=getClass().getResourceAsStream(root+name)){return stream.readAllBytes();}
                catch(Exception e){throw new IllegalStateException(e);}
            });
            assertEquals(spec.joints.length,recovery.n);
            var obs=new PolicyObservation(spec);
            if(!spec.cyclic) {
                double[] state=spec.initialPose.clone(),rootState=new double[13];System.arraycopy(state,0,rootState,0,7);
                float[] first=obs.build(obs.context(rootState,spec.defaults,new double[spec.joints.length],new float[spec.actionJoints.length],new double[3]));
                int frame=9+3*spec.actionJoints.length;
                assertEquals(robot.equals("k1")?690:720,first.length);
                assertEquals(robot.equals("k1")?-1:0,first[5],"K1 repeats the initial gravity; T1 begins with zero history");
                assertEquals(-1,first[first.length-frame+5],"Latest frame always contains measured gravity");
            }
        }
    }
}
