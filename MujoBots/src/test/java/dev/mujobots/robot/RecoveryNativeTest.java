package dev.mujobots.robot;
import dev.mujobots.controller.t2.T2WalkController;
import dev.mujobots.controller.t2.T2RecoveryController;
import dev.mujobots.controller.t2.T2Pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackends;
import dev.mujobots.api.RobotRecoveryStatus;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** Actual original-robot contacts and torque-only get-up; no root writes after initial setup. */
final class RecoveryNativeTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(RecoveryNativeTest.class.getClassLoader().getResource("assets/mujobots/robots/t2/profile.json") != null, "Required robot pack assets are not installed");
    }

    @Test void supineAndProneRecoverAndContinueWalkingWithoutPoseAssistance() throws Exception {
        T2Pack pack=T2Pack.instance();
        Path assets=Files.createTempDirectory("mujobots-recovery-");
        for(var entry:pack.manifest.getAsJsonArray("modelFiles")) {
            String name=entry.getAsString();Path target=assets.resolve(name);Files.createDirectories(target.getParent());
            try(var input=T2Pack.instance().resource(name)){Files.copy(input,target);}
        }
        JsonObject profile;
        try(var input=new InputStreamReader(T2Pack.instance().resource("recovery-profile.json"),StandardCharsets.UTF_8)) {
            profile=JsonParser.parseReader(input).getAsJsonObject();
        }
        int[] toUrdf=profile.getAsJsonArray("LAB_TO_URDF").asList().stream().mapToInt(v->v.getAsInt()).toArray();
        JsonArray cases=new JsonArray();
        for(String name:new String[]{"supine","prone"}) {
            var variant=profile.getAsJsonObject("variants").getAsJsonObject(name);
            double[] qlab=variant.getAsJsonArray("positions").get(0).getAsJsonArray().asList().stream().mapToDouble(v->v.getAsDouble()).toArray();
            double[] initialQ=new double[31];for(int i=0;i<31;i++)initialQ[i]=qlab[toUrdf[i]];
            double[] rotation=variant.getAsJsonArray("rotations").get(0).getAsJsonArray().asList().stream()
                .flatMap(v->v.getAsJsonArray().asList().stream()).mapToDouble(v->v.getAsDouble()).toArray();
            var quat=new org.joml.Quaterniond().setFromNormalized(new org.joml.Matrix3d(
                rotation[0],rotation[3],rotation[6],rotation[1],rotation[4],rotation[7],rotation[2],rotation[5],rotation[8]));
            String prefix="recovery_",trunk=prefix+"trunk";
            String[] joints=pack.qualify(prefix,pack.joints);
            T2RecoveryController recovery=new T2RecoveryController(pack);
            T2WalkController walk=new T2WalkController(pack);
            JsonArray trace=new JsonArray();
            boolean requested=false,recovered=false,restored=false;
            double recoveredAt=-1,startWalkX=0,minimumAfter=1;
            try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
                world.rebuild("""
                    <mujoco><option timestep='.002' integrator='implicitfast' gravity='0 0 -9.81'/>
                    <worldbody><geom type='plane' size='30 30 .1' friction='.8 .005 .0001'/></worldbody></mujoco>
                    """,new RobotModel[]{new RobotModel(prefix,assets.resolve(pack.manifest.get("model").getAsString()),"trunk")});
                world.setState(trunk,new double[]{0,0,.45,quat.w,quat.x,quat.y,quat.z,0,0,0,0,0,0});
                world.jointPositions(joints,initialQ);
                for(int step=0;step<8500;step++) {
                    double[] q=world.jointPositions(joints),dq=world.jointVelocities(joints);
                    double[] pose=world.bodyPoses(new String[]{trunk}),orientation=Arrays.copyOfRange(pose,3,7);
                    double[] gyro=world.sensor(prefix+"angular-velocity");
                    recovery.observe(orientation,gyro);
                    if(!requested&&recovery.status().available()) {
                        assertTrue(recovery.request());requested=true;
                    }
                    if(recovery.consumeHandoff()) {
                        walk.resetAfterRecovery();recovered=true;recoveredAt=world.time();startWalkX=pose[0];
                    }
                    double[] controls;
                    if(recovery.status().ownsBody())controls=recovery.substep(q,dq,orientation,gyro);
                    else {
                        walk.command(recovered&&world.time()-recoveredAt>1?.25:0,0,0);
                        controls=walk.substep(q,dq,orientation,gyro);
                    }
                    world.controls(joints,controls);world.step(1);
                    if(!restored&&recovery.status().state()==RobotRecoveryStatus.State.RECOVERING) {
                        var saved=recovery.save();recovery=new T2RecoveryController(pack);recovery.restore(saved);
                        assertEquals(saved,recovery.save(),"Mid-recovery schedule and policy state must round-trip");restored=true;
                    }
                    if(step%50==0) {
                        double[] root=world.state(trunk);double upright=1-2*(root[4]*root[4]+root[5]*root[5]);
                        JsonObject sample=new JsonObject();sample.addProperty("time",world.time());sample.addProperty("height",root[2]);
                        sample.addProperty("upright",upright);sample.addProperty("state",recovery.status().state().name());sample.addProperty("x",root[0]);trace.add(sample);
                        if(recovered&&world.time()-recoveredAt>1)minimumAfter=Math.min(minimumAfter,upright);
                    }
                    if(recovered&&world.time()-recoveredAt>4)break;
                }
                double[] finalRoot=world.state(trunk);
                JsonObject result=new JsonObject();result.addProperty("variant",name);result.addProperty("requested",requested);
                result.addProperty("recovered",recovered);result.addProperty("recoveredAt",recoveredAt);result.addProperty("restoredMidPolicy",restored);
                result.addProperty("finalState",recovery.status().state().name());result.addProperty("minimumUprightAfterHandoff",minimumAfter);
                result.addProperty("walkDisplacementX",finalRoot[0]-startWalkX);result.add("trace",trace);cases.add(result);
            }
        }
        JsonObject receipt=new JsonObject();receipt.addProperty("scope","two declared initial poses; native floor contacts; torque-only recovery and WALK");
        receipt.addProperty("rootWritesAfterInitialSetup",0);receipt.add("cases",cases);
        Path output=Path.of(System.getProperty("mujobots.recoveryReceipt","build/reports/recovery-native.json"));
        Files.createDirectories(output.toAbsolutePath().getParent());Files.writeString(output,receipt.toString());
        for(var item:cases) {
            var result=item.getAsJsonObject();String label=result.get("variant").getAsString();
            assertTrue(result.get("recovered").getAsBoolean(),label+" get-up failed; receipt="+output);
            assertTrue(result.get("restoredMidPolicy").getAsBoolean(),label+" must test restore while policy owns body");
            assertTrue(result.get("minimumUprightAfterHandoff").getAsDouble()>.8,label+" must remain upright after WALK handoff");
            assertTrue(Math.abs(result.get("walkDisplacementX").getAsDouble())>.25,label+" must physically resume WALK");
        }
    }
}
