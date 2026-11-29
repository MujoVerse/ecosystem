package dev.mujobots.robot;
import dev.mujobots.controller.g1.G1SonicController;
import dev.mujobots.controller.g1.G1Pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackends;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/** Real G1/ground contacts, original SONIC graphs and torque-only movement. */
final class G1NativeTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(G1NativeTest.class.getClassLoader().getResource("assets/mujobots/robots/g1/policies/model_encoder.onnx") != null, "Required robot pack assets are not installed");
    }

    @Test void standThenWalkWithNativeContactsAndPersistentControllerState() throws Exception {
        G1Pack pack=G1Pack.instance();
        Path xml=Path.of(getClass().getClassLoader().getResource(G1Pack.RESOURCE+"model.xml").toURI());
        String prefix="g1_test_",pelvis=prefix+"pelvis";String[] joints=pack.qualify(prefix,pack.joints);
        G1SonicController controller=new G1SonicController(pack);JsonArray trace=new JsonArray();
        double startWalkX=0,minimumUpright=1,maximumHeightError=0;boolean restored=false;
        try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            world.rebuild("<mujoco><option timestep='.002' integrator='implicitfast'/><worldbody><geom type='plane' size='30 30 .1' friction='1 .005 .0001'/></worldbody></mujoco>",new RobotModel[]{new RobotModel(prefix,xml,"pelvis")});
            world.jointPositions(joints,pack.defaults);world.setState(pelvis,new double[]{0,0,pack.rootHeight,1,0,0,0,0,0,0,0,0,0});
            for(int step=0;step<4500;step++) {
                double[] root=world.state(pelvis),q=world.jointPositions(joints),dq=world.jointVelocities(joints);
                controller.command(step<1500?0:.3,0,0);
                double[] torque=controller.substep(q,dq,Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13));
                world.controls(joints,torque);double before=world.time();world.step(1);assertTrue(world.time()>before,"No numerical time reset");
                if(step==1499)startWalkX=world.state(pelvis)[0];
                if(step==2017){var saved=controller.save();controller=new G1SonicController(pack);controller.restore(saved);assertEquals(saved,controller.save());restored=true;}
                if(step%50==0){root=world.state(pelvis);double upright=1-2*(root[4]*root[4]+root[5]*root[5]);minimumUpright=Math.min(minimumUpright,upright);
                    maximumHeightError=Math.max(maximumHeightError,Math.abs(root[2]-pack.rootHeight));
                    JsonObject sample=new JsonObject();sample.addProperty("time",world.time());sample.addProperty("x",root[0]);sample.addProperty("height",root[2]);sample.addProperty("upright",upright);trace.add(sample);
                    for(double value:root)assertTrue(Double.isFinite(value),"Native G1 state must remain finite");}
            }
            JsonObject receipt=new JsonObject();receipt.addProperty("nativeVersion",PhysicsBackends.version(PhysicsBackends.MUJOCO));receipt.addProperty("rootWritesAfterSetup",0);receipt.addProperty("physicsSteps",4500);receipt.addProperty("policySteps",controller.policySteps());
            receipt.addProperty("minimumUpright",minimumUpright);receipt.addProperty("maximumHeightError",maximumHeightError);receipt.addProperty("walkDisplacementX",world.state(pelvis)[0]-startWalkX);receipt.addProperty("restoredMidWalk",restored);receipt.add("trace",trace);
            Path output=Path.of("build/reports/g1-native.json");Files.createDirectories(output.getParent());Files.writeString(output,receipt.toString());
            assertTrue(minimumUpright>.75,"G1 must remain upright; see "+output);
            assertTrue(maximumHeightError<.2,"G1 must not sink or leap; see "+output);
            assertTrue(world.state(pelvis)[0]-startWalkX>.25,"G1 must physically walk forward; see "+output);
            assertEquals(450,controller.policySteps(),"50 Hz across 500 Hz native steps");
        }
    }
}
