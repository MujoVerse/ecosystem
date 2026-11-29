package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RobotPhysicsTest {
    @TempDir Path directory;
    private static final String BASE = "<mujoco><option timestep='.002' gravity='0 0 0'/><worldbody/></mujoco>";

    private Path robot() throws IOException {
        Files.createDirectories(directory.resolve("meshes"));
        Files.writeString(directory.resolve("meshes/tetra.obj"), "v 0 0 0\nv .1 0 0\nv 0 .1 0\nv 0 0 .1\nf 1 3 2\nf 1 2 4\nf 1 4 3\nf 2 3 4\n");
        Path path = directory.resolve("robot.xml");
        Files.writeString(path, """
            <mujoco>
              <compiler meshdir='meshes'/><option timestep='.001' gravity='0 0 -4'/>
              <asset><mesh name='visual' file='tetra.obj'/></asset>
              <default><default class='visual'><geom contype='0' conaffinity='0'/></default></default>
              <worldbody>
                <geom name='embedded_floor' type='plane' pos='0 0 2' size='5 5 1'/>
                <body name='trunk' pos='0 0 1'>
                  <freejoint name='root'/><geom type='box' size='.1 .1 .1' mass='1'/>
                  <site name='imu'/><geom class='visual' type='mesh' mesh='visual' mass='0'/>
                  <body name='link' pos='0 0 .4'>
                    <joint name='hinge' axis='0 1 0'/><geom type='sphere' size='.1' mass='.2'/>
                  </body>
                </body>
              </worldbody>
              <actuator><general name='drive' joint='hinge' dyntype='filterexact' dynprm='.05' nsample='4'/></actuator>
              <sensor><jointpos name='encoder' joint='hinge'/><gyro name='gyro' site='imu'/>
                <jointvel name='delayed' joint='hinge' nsample='3' delay='.002'/></sensor>
            </mujoco>
            """);
        return path;
    }

    @Test void subtreeAttachmentIncludesResourcesActuatorsSensorsAndTwoIndependentInstances() throws IOException {
        Path source = robot();
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(BASE, new RobotModel[]{new RobotModel("a_", source, "trunk"), new RobotModel("b_", source, "trunk")});
            assertEquals(.002, physics.timestep());
            double[] a = physics.state("a_trunk"), b = physics.state("b_trunk");
            a[0] = -2; b[0] = 2;
            physics.setState("a_trunk", a); physics.setState("b_trunk", b);
            physics.jointPositions(new String[]{"a_hinge", "b_hinge"}, new double[]{.25, -.3});
            physics.controls(new String[]{"a_drive", "b_drive"}, new double[]{.15, -.1});
            assertArrayEquals(new double[]{.25}, physics.sensor("a_encoder"), 1e-12);
            assertEquals(3, physics.sensor("b_gyro").length);
            assertEquals(14, physics.bodyPoses(new String[]{"a_trunk", "a_link"}).length);
            physics.step(10);
            // Source's own plane and gravity must not enter the parent world.
            assertEquals(1, physics.state("a_trunk")[2], .01);
            assertEquals(.02, physics.time(), 1e-12);
            assertTrue(physics.jointPositions(new String[]{"a_hinge"})[0] > 0);
            assertTrue(physics.jointPositions(new String[]{"b_hinge"})[0] < 0);
        }
    }

    @Test void namedArticulatedIntegrationStateSurvivesSceneReorderingAndSnapshotReload() throws IOException {
        Path source = robot();
        RobotModel model = new RobotModel("robot_", source, "trunk");
        byte[] saved;
        double[] positions, velocities;
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(BASE, new RobotModel[]{model});
            physics.jointPositions(new String[]{"robot_hinge"}, new double[]{.4});
            physics.jointVelocities(new String[]{"robot_hinge"}, new double[]{.2});
            physics.controls(new String[]{"robot_drive"}, new double[]{.3});
            physics.externalWrench("robot_trunk", new double[]{.1, 0, 0, 0, 0, .02});
            physics.step(20);
            saved = physics.snapshot("robot_");
            positions = physics.jointPositions(new String[]{"robot_root", "robot_hinge"});
            velocities = physics.jointVelocities(new String[]{"robot_root", "robot_hinge"});
            String reordered = "<mujoco><option timestep='.002' gravity='0 0 0'/><worldbody><body name='new' pos='10 0 0'><freejoint name='new_root'/><geom type='sphere' size='.1'/></body></worldbody></mujoco>";
            physics.rebuild(reordered, new RobotModel[]{model});
            assertArrayEquals(saved, physics.snapshot("robot_"));
            assertArrayEquals(positions, physics.jointPositions(new String[]{"robot_root", "robot_hinge"}), 0);
            assertArrayEquals(velocities, physics.jointVelocities(new String[]{"robot_root", "robot_hinge"}), 0);
            assertArrayEquals(new double[]{.3}, physics.controls(new String[]{"robot_drive"}), 0);
            assertEquals(.04, physics.time(), 1e-12);
        }
        try (var restored = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            restored.rebuild(BASE, new RobotModel[]{model});
            restored.time(17);
            restored.restore(saved);
            assertArrayEquals(saved, restored.snapshot("robot_"));
            assertArrayEquals(positions, restored.jointPositions(new String[]{"robot_root", "robot_hinge"}), 0);
            assertArrayEquals(velocities, restored.jointVelocities(new String[]{"robot_root", "robot_hinge"}), 0);
            assertEquals(17, restored.time(), "Participant snapshots must not change shared scene time");
            restored.step(1);
            assertTrue(Double.isFinite(restored.state("robot_trunk")[0]));
        }
    }

    @Test void badAttachmentAndBadSnapshotLeaveExistingWorldUsable() throws IOException {
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(BASE, new RobotModel[]{new RobotModel("r_", robot(), "trunk")});
            byte[] before = physics.snapshot("r_");
            assertThrows(IllegalArgumentException.class, () -> physics.rebuild(BASE,
                new RobotModel[]{new RobotModel("x_", directory.resolve("missing.xml"), "trunk")}));
            assertArrayEquals(before, physics.snapshot("r_"));
            assertThrows(IllegalArgumentException.class, () -> physics.restore(new byte[]{1, 2, 3}));
            assertArrayEquals(before, physics.snapshot("r_"));
            assertThrows(IllegalArgumentException.class, () -> physics.jointPositions(new String[]{"r_hinge"}, new double[]{1, 2}));
            assertThrows(IllegalArgumentException.class, () -> physics.controls(new String[]{"r_drive"}, new double[]{Double.NaN}));
            assertThrows(IllegalArgumentException.class, () -> physics.sensor("absent"));
            physics.step(1);
        }
    }

    @Test void contactWrenchHasReciprocalWorldForceAndSupportSign() {
        String scene = """
            <mujoco><option timestep='.002' gravity='0 0 -9.81' integrator='implicitfast'/><worldbody>
              <body name='platform' pos='0 0 -.25'><geom type='box' size='2 2 .25'/></body>
              <body name='cube' pos='0 0 1'><freejoint name='cube_root'/><geom type='box' size='.2 .2 .2' mass='2'/></body>
            </worldbody></mujoco>
            """;
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene);
            physics.step(1500);
            double[] support = physics.contactWrench("cube"), reaction = physics.contactWrench("platform");
            assertEquals(19.62, support[2], .03);
            assertArrayEquals(support, physics.contactWrenchBetween("cube", "platform"), 1e-10);
            assertArrayEquals(reaction, physics.contactWrenchBetween("platform", "cube"), 1e-10);
            assertArrayEquals(new double[6], physics.contactWrenchBetween("cube", "cube"), 0);
            assertArrayEquals(new double[6], physics.contactWrenchBetween("world", "cube"), 0);
            assertArrayEquals(support, physics.contactWrenchBetween("cube", "world"), 1e-10);
            for (int i = 0; i < 3; i++) assertEquals(-support[i], reaction[i], 1e-10);
            assertEquals(0, support[0], 1e-8);
            assertEquals(0, support[1], 1e-8);
            // Internal contacts vanish when querying the entire world subtree.
            assertArrayEquals(new double[6], physics.contactWrench("world"), 0);
        }
    }

    @Test void persistentExternalWrenchUsesForceUnitsAndCanBeCleared() {
        String scene = "<mujoco><option timestep='.002' gravity='0 0 0'/><worldbody><body name='cube'><freejoint name='root'/><geom type='sphere' size='.1' mass='2'/></body></worldbody></mujoco>";
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene);
            physics.externalWrench("cube", new double[]{4, 0, 0, 0, 0, 0});
            physics.step(100);
            assertEquals(.4, physics.state("cube")[7], 1e-10);
            physics.externalWrench("cube", new double[6]);
            physics.step(100);
            assertEquals(.4, physics.bodyVelocity("cube")[0], 1e-10);
            physics.timestep(.001);
            assertEquals(.001, physics.timestep());
            assertThrows(IllegalArgumentException.class, () -> physics.timestep(0));
        }
    }

    @Test void articulatedImpulseUsesTheCurrentIntegratedPose() {
        String scene = """
            <mujoco><option timestep='.01' gravity='0 0 0'/><worldbody>
              <body name='root'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/>
                <body name='arm' pos='0 0 .5'><joint name='hinge' axis='0 1 0'/>
                  <geom type='capsule' fromto='0 0 0 .8 0 0' size='.03' mass='1' contype='0' conaffinity='0'/>
                </body>
              </body>
            </worldbody></mujoco>
            """;
        String[] joints = {"free", "hinge"};
        try (var integrated = PhysicsBackends.create(PhysicsBackends.MUJOCO); var fresh = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            integrated.rebuild(scene);
            integrated.jointVelocities(joints, new double[]{0, 0, 0, 0, 0, 0, 15});
            integrated.step(1);
            fresh.rebuild(scene);
            fresh.jointPositions(joints, integrated.jointPositions(joints));
            fresh.jointVelocities(joints, integrated.jointVelocities(joints));
            integrated.impulse("root", 1, 2, 3);
            fresh.impulse("root", 1, 2, 3);
            assertArrayEquals(fresh.jointVelocities(joints), integrated.jointVelocities(joints), 1e-10,
                "An articulated impulse must not use the previous integration pose's mass matrix");
        }
    }

    @Test void ballAndSlideWidthsAndQuaternionNormalizationArePreserved() {
        String body = "<body name='root_body'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/>"
            + "<body name='ball_body' pos='0 0 .4'><joint name='ball' type='ball'/><geom type='sphere' size='.1' mass='1'/>"
            + "<body name='slider_body' pos='0 0 .4'><joint name='slide' type='slide' axis='1 0 0'/><geom type='sphere' size='.1' mass='1'/></body></body></body>";
        String scene = "<mujoco><option gravity='0 0 0'/><worldbody>" + body + "</worldbody></mujoco>";
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene);
            String[] joints = {"free", "ball", "slide"};
            physics.jointPositions(joints, new double[]{1, 2, 3, 2, 0, 0, 0, 0, 2, 0, 0, .7});
            physics.jointVelocities(joints, new double[]{.1, .2, .3, .4, .5, .6, .7, .8, .9, 1});
            double[] positions = physics.jointPositions(joints), velocities = physics.jointVelocities(joints);
            assertEquals(1, positions[3]);
            assertEquals(1, positions[8]);
            assertEquals(12, positions.length);
            assertEquals(10, velocities.length);
            byte[] snapshot = physics.snapshot("");
            physics.rebuild(scene.replace("<worldbody>", "<worldbody><body name='other' pos='10 0 0'><freejoint name='other_free'/><geom type='sphere' size='.1'/></body>"));
            assertArrayEquals(positions, physics.jointPositions(joints), 0);
            assertArrayEquals(velocities, physics.jointVelocities(joints), 0);
            physics.step(2);
            physics.restore(snapshot);
            assertArrayEquals(positions, physics.jointPositions(joints), 0);
            assertArrayEquals(velocities, physics.jointVelocities(joints), 0);
        }
    }
}
