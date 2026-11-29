package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

/** Optional pinned local exports; original firmware fixtures are never redistributed. */
class BoosterRecoveryTest {
    static Path evidence() {
        String path=System.getenv("MUJOBOTS_RECOVERY_EVIDENCE");
        Assumptions.assumeTrue(path!=null,"Set MUJOBOTS_RECOVERY_EVIDENCE to the reviewed local export/fixture directory");
        return Path.of(path);
    }
    static JsonObject json(Path path)throws Exception{return JsonParser.parseString(Files.readString(path)).getAsJsonObject();}
    static double[] values(JsonObject o,String key){return o.getAsJsonArray(key).asList().stream().mapToDouble(JsonElement::getAsDouble).toArray();}
    static BoosterRecoveryPolicy policy(String robot)throws Exception {
        Path root=evidence().resolve("exported/"+robot);var p=json(root.resolve("recovery.json"));
        return new BoosterRecoveryPolicy(p,PolicySpec.strings(p,"joints"),Files.readAllBytes(root.resolve("recovery.rvmlp")));
    }
    @Test void unchangedWeightsMatchOriginalTorch()throws Exception {
        for(String robot:new String[]{"k1","t1"}) {
            var policy=policy(robot);
            var samples=JsonParser.parseString(Files.readString(evidence().resolve("exported/"+robot+"/network-parity.json"))).getAsJsonArray();
            for(var sample:samples) {
                var s=sample.getAsJsonObject();float[] actual=policy.predict(values(s,"observation"));double[] expected=values(s,"action");
                for(int i=0;i<actual.length;i++)assertEquals(expected[i],actual[i],3e-4,robot+" Torch action "+i);
            }
        }
    }
    @Test void observationsAndSerialPvtMatchFortyOriginalFirmwareCalls()throws Exception {
        var cases=json(evidence().resolve("original-controller-parity.json")).getAsJsonArray("cases");
        double max=0;
        var policies=java.util.Map.of("k1",policy("k1"),"t1",policy("t1"));
        for(var item:cases) {
            var c=item.getAsJsonObject();var input=c.getAsJsonObject("input");var expected=c.getAsJsonObject("output");
            var p=policies.get(input.get("robot").getAsString());int d=input.get("direction").getAsInt();
            var actual=p.command(d,input.get("time").getAsDouble(),values(input,"joint_command"),values(input,"last_action"),
                values(input,"previous_targets"),values(input,"q"),values(input,"dq"));
            double[] obs=p.observation(d,input.get("phase").getAsDouble(),values(input,"joint_command"),values(input,"gravity_command"),
                input.get("height_command").getAsDouble(),values(input,"q"),values(input,"dq"),values(input,"quaternion"),
                values(input,"gyro"),values(input,"last_action"));
            var outputs=java.util.Map.of("observation",obs,"targets",actual.targets(),"kp",actual.kp(),"kd",actual.kd(),"feedforward",actual.feedforward());
            for(var output:outputs.entrySet()) {
                double[] wanted=values(expected,output.getKey());
                assertArrayEquals(wanted,output.getValue(),2e-6,input.get("robot")+" "+d+" "+input.get("time")+" "+output.getKey());
                for(int i=0;i<wanted.length;i++)max=Math.max(max,Math.abs(wanted[i]-output.getValue()[i]));
            }
        }
        var receipt=new JsonObject();receipt.addProperty("cases",cases.size());receipt.addProperty("maxAbsoluteError",max);
        receipt.addProperty("passed",true);Files.writeString(evidence().resolve("java-original-parity.json"),receipt.toString());
    }
    @Test void corruptOrMismatchedAssetsAndSavedHistoryFailClosed()throws Exception {
        Path root=evidence().resolve("exported/k1");var p=json(root.resolve("recovery.json"));byte[] bytes=Files.readAllBytes(root.resolve("recovery.rvmlp"));
        String[] joints=PolicySpec.strings(p,"joints");byte[] changed=bytes.clone();changed[changed.length-1]^=1;
        assertThrows(IllegalArgumentException.class,()->new BoosterRecoveryPolicy(p,joints,changed));
        String[] swapped=joints.clone();swapped[0]=joints[1];swapped[1]=joints[0];
        assertThrows(IllegalArgumentException.class,()->new BoosterRecoveryPolicy(p,swapped,bytes));
        var bad=p.deepCopy();bad.getAsJsonObject("variants").getAsJsonObject("faceup").getAsJsonArray("joint").remove(0);
        assertThrows(IllegalArgumentException.class,()->new BoosterRecoveryPolicy(bad,joints,bytes));
        var controller=new BoosterRecoveryController(policy("k1"));assertFalse(controller.request());
        for(int i=0;i<250;i++)controller.observe(new double[]{Math.sqrt(.5),0,Math.sqrt(.5),0},new double[3]);
        assertTrue(controller.request());assertFalse(controller.request());
        controller.substep(new double[22],new double[22],new double[]{Math.sqrt(.5),0,Math.sqrt(.5),0},new double[3]);
        var saved=controller.save();var restored=new BoosterRecoveryController(policy("k1"));restored.restore(saved);assertEquals(saved,restored.save());
        saved.getCompound("policy").putInt("countdown",-1);
        assertThrows(IllegalArgumentException.class,()->restored.restore(saved));
        assertThrows(IllegalArgumentException.class,()->BoosterRecoveryPolicy.gravity(new double[4]));
    }
    @Test void unsuccessfulEpisodeOffersExplicitRetryWithoutResettingPhysicalState()throws Exception {
        var recovery=new BoosterRecoveryController(policy("k1"));
        double[] quaternion={Math.sqrt(.5),0,Math.sqrt(.5),0},q=new double[22],dq=new double[22],gyro=new double[3];
        for(int i=0;i<250;i++)recovery.observe(quaternion,gyro);
        assertTrue(recovery.request());
        for(int i=0;i<6500&&recovery.status().state()!=dev.mujobots.api.RobotRecoveryStatus.State.FAILED;i++) {
            recovery.observe(quaternion,gyro);recovery.substep(q,dq,quaternion,gyro);
        }
        assertEquals(dev.mujobots.api.RobotRecoveryStatus.State.FAILED,recovery.status().state());
        long before=recovery.status().policySteps();assertTrue(recovery.request());assertFalse(recovery.request());
        recovery.substep(q,dq,quaternion,gyro);
        assertEquals(dev.mujobots.api.RobotRecoveryStatus.State.PREPARING,recovery.status().state());
        assertEquals(before+1,recovery.status().policySteps());
        assertArrayEquals(new double[22],q,"Retry has no physical-state mutation sink");
    }
}
