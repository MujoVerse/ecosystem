package dev.minepilot.bridge;

import dev.mujocraft.api.RobotModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BodyModelTest {
    @TempDir Path directory;
    @Test void includesFixedBodiesAndFreeJointInMjcfOrderAndResolvesIncludes() throws Exception {
        Path path=directory.resolve("model.xml");
        Files.writeString(path,"<mujoco><worldbody><body name='root'><freejoint name='base'/><body name='fixed'/><include file='arm.xml'/></body></worldbody></mujoco>");
        Files.writeString(directory.resolve("arm.xml"),"<mujocoinclude><body name='arm'><joint name='elbow' type='hinge'/><body name='tip'/></body></mujocoinclude>");
        BodyModel model=new BodyModel(new RobotModel("instance_",path,"root"));
        assertEquals(List.of("root","fixed","arm","tip"),model.bodyNames());
        assertEquals(List.of("base","elbow"),model.jointNames());
        assertArrayEquals(new String[]{"instance_root","instance_fixed","instance_arm","instance_tip"},model.qualifiedBodies());
        assertEquals(64,model.id().length());
        assertEquals("wxyz",model.describe("robot","asset").get("quaternion_order").getAsString());
        Files.writeString(directory.resolve("arm.xml"),"<mujocoinclude><body name='different_arm'/></mujocoinclude>");
        BodyModel changed=new BodyModel(new RobotModel("instance_",path,"root"));
        assertNotEquals(model.id(),changed.id(),"Included XML contributes to model identity");
        assertEquals(model.describe("r","a").get("mjcf_sha256"),changed.describe("r","a").get("mjcf_sha256"));
    }
    @Test void failsExplicitlyForUnsupportedGeneratedBodiesRatherThanEmittingAPartialModel() throws Exception {
        Path path=directory.resolve("generated.xml");
        Files.writeString(path,"<mujoco><worldbody><body name='root'><replicate count='3'><body name='leg'/></replicate></body></worldbody></mujoco>");
        assertThrows(IllegalArgumentException.class,()->new BodyModel(new RobotModel("prefix_",path,"root")));
    }
}
