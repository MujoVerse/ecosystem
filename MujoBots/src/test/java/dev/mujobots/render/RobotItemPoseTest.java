package dev.mujobots.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RobotItemPoseTest {
    @TempDir Path directory;
    @Test void staticForwardPoseIncludesDefaultJointAndMinecraftBasis() throws Exception {
        Path model=directory.resolve("robot.xml");
        Files.writeString(model,"""
            <mujoco><worldbody><body name="root" pos="0 0 1"><freejoint/>
            <geom type="sphere" size=".1" mass="1"/>
            <body name="arm" pos="0 0 1"><joint name="hinge" axis="0 1 0"/>
            <geom type="capsule" size=".05" fromto="0 0 0 0 0 1" mass="1"/>
            <body name="tip" pos="0 0 1"><geom type="sphere" size=".05" mass=".1"/></body>
            </body></body></worldbody></mujoco>
            """);
        var pose=RobotItemPose.solve(model,"root",List.of("root","arm","tip"),new String[]{"hinge"},new double[]{Math.PI/2});
        assertEquals(3,pose.sample().linkCount());
        float[] arm=pose.sample().linkPosition(1),tip=pose.sample().linkPosition(2);
        assertEquals(1,tip[0]-arm[0],1e-5);
        assertEquals(0,tip[1]-arm[1],1e-5);
        assertEquals(0,tip[2]-arm[2],1e-5);
        assertEquals(0,pose.sample().step());
        assertEquals(List.of("root","arm","tip"),pose.bodies());
    }
}
