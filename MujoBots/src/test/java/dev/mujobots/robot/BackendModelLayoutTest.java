package dev.mujobots.robot;

import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

/** Real released model packages, with the native binaries used by the game. */
final class BackendModelLayoutTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(BackendModelLayoutTest.class.getClassLoader().getResource("assets/mujobots/robots/t2/profile.json") != null || BackendModelLayoutTest.class.getClassLoader().getResource("assets/mujobots/robots/g1/profile.json") != null, "Required robot pack assets are not installed");
    }

    @Test void t2DerivedMjcfLayoutMatchesNativeQposQvel() throws Exception { verify("robots/t2/model/T2_v1p2_31dof.xml","trunk",31); }
    @Test void g1DerivedMjcfLayoutMatchesNativeQposQvel() throws Exception { verify("robots/g1/model.xml","pelvis",29); }
    private void verify(String asset,String root,int hinges) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(getClass().getClassLoader().getResource("assets/mujobots/"+asset)!=null,"Required robot pack is missing: "+asset);
        Path path=Path.of(getClass().getClassLoader().getResource("assets/mujobots/"+asset).toURI());
        RobotModel model=new RobotModel("probe_",path,root);
        String scene="<mujoco><worldbody/></mujoco>";
        var derived=MjcfLayout.read(scene,new RobotModel[]{model});String[] names=derived.jointNames();
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(scene,new RobotModel[]{model});derived.crossCheck(backend);
            var joints=backend.jointLayout(names);
            assertEquals(hinges+1,joints.size());
            assertEquals(hinges+7,backend.jointPositions(names).length);
            assertEquals(hinges+6,backend.jointVelocities(names).length);
            assertEquals(1,joints.stream().filter(j->j.type()==PhysicsBackend.JointType.FREE).count());
            assertEquals(hinges,joints.stream().filter(j->j.type()==PhysicsBackend.JointType.HINGE).count());
        }
    }
}
