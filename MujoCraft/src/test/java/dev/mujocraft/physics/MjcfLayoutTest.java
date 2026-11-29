package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static dev.mujocraft.physics.PhysicsBackend.*;
import static org.junit.jupiter.api.Assertions.*;

final class MjcfLayoutTest {
    @TempDir Path directory;
    @Test void jointRangesUseEffectiveDefaultsAndUnits() {
        String xml="""
            <mujoco><default><joint range='-90 45'/><default class='limb'>
              <default class='loose'><joint limited='false'/></default>
            </default></default><worldbody><body childclass='limb'>
              <joint name='hinge'/><joint name='slide' type='slide' range='-.1 .2'/>
              <joint name='loose' class='loose'/><freejoint name='root'/>
            </body></worldbody></mujoco>
            """;
        var layout=MjcfLayout.read(xml,new RobotModel[0]);
        assertEquals(new MjcfLayout.JointRange(-Math.PI/2,Math.PI/4),layout.jointRange("hinge"));
        assertEquals(new MjcfLayout.JointRange(-.1,.2),layout.jointRange("slide"));
        assertNull(layout.jointRange("loose"));
        assertNull(layout.jointRange("root"));

        String explicit=xml.replace("<default>","<compiler angle='radian' autolimits='false'/><default>")
            .replace("name='hinge'","name='hinge' limited='true' range='-.4 .2'");
        layout=MjcfLayout.read(explicit,new RobotModel[0]);
        assertEquals(new MjcfLayout.JointRange(-.4,.2),layout.jointRange("hinge"));
        assertNull(layout.jointRange("slide"));
    }
    @Test void defaultClassesAndBodyChildclassResolveJointDimensions() {
        String xml="""
            <mujoco><default><joint type='slide'/><default class='round'><joint type='ball'/>
              <default class='scalar'><joint type='hinge'/></default></default></default><worldbody>
              <body name='root'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/>
                <body name='a' childclass='round'><joint name='ball'/><geom type='sphere' size='.1' mass='1'/>
                  <body name='b'><joint name='hinge' class='scalar'/><geom type='sphere' size='.1' mass='1'/>
                    <body name='c' childclass='main'><joint name='slide'/><geom type='sphere' size='.1' mass='1'/></body>
                  </body></body></body></worldbody></mujoco>
            """;
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(xml);
            assertEquals(List.of(JointType.FREE,JointType.BALL,JointType.HINGE,JointType.SLIDE),
                backend.jointLayout(new String[]{"free","ball","hinge","slide"}).stream().map(JointLayout::type).toList());
        }
    }
    @Test void attachmentIncludesAreExpandedAndSensorsComeFromElementTypes() throws Exception {
        Files.writeString(directory.resolve("parts.xml"),"<mujocoinclude><body name='root'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/><site name='imu'/></body></mujocoinclude>");
        Path file=directory.resolve("robot.xml");Files.writeString(file,"<mujoco><worldbody><include file='parts.xml'/></worldbody><sensor><gyro name='gyro' site='imu'/></sensor></mujoco>");
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild("<mujoco><worldbody/></mujoco>",new RobotModel[]{new RobotModel("r_",file,"root")});
            assertEquals(7,backend.jointLayout(new String[]{"r_free"}).getFirst().qposDimension());
            assertEquals(SensorType.GYROSCOPE,backend.sensorType("r_gyro"));
        }
    }
    @Test void incorrectJavaDimensionsFailLoudlyAgainstExistingNativeReads() {
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(BackendConformance.SCENE);
            var wrong=MjcfLayout.read(BackendConformance.SCENE.replace("type='ball'","type='slide'"),new RobotModel[0]);
            assertTrue(assertThrows(IllegalStateException.class,()->wrong.crossCheck(backend)).getMessage().contains("layout mismatch"));
        }
    }
    @Test void nativeLegacySnapshotIsAcceptedOnlyOnMujocoAndUpgradedOnWrite() {
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(BackendConformance.SCENE);
            byte[] tagged=backend.snapshot();
            byte[] raw=BackendSnapshot.decode(tagged,"mujoco",ModelVersions.read(BackendConformance.SCENE,new RobotModel[0]).all());
            backend.jointPositions(new String[]{"hinge"},new double[]{.4});backend.restore(raw);
            assertArrayEquals(tagged,backend.snapshot());
            try(var fake=new FakeBackend()) {fake.rebuild(BackendConformance.SCENE);assertThrows(IllegalArgumentException.class,()->fake.restore(raw));}
        }
    }
    @Test void unnamedBodyNamedJointAndActuatorScopesRejectChangedModel() {
        String xml="<mujoco><worldbody><body><joint name='hinge'/><geom type='sphere' size='.1' mass='1'/></body></worldbody><actuator><motor name='drive' joint='hinge'/></actuator></mujoco>";
        for(String prefix:new String[]{"hinge","drive"})try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(xml);byte[] saved=backend.snapshot(prefix);
            backend.rebuild(xml.replace("mass='1'","mass='3'"));
            assertThrows(IllegalArgumentException.class,()->backend.restore(saved),prefix);
        }
    }
    @Test void fixedOrHingedRootPlacementIsPartOfModelVersion() {
        String xml="<mujoco><worldbody><body name='root' pos='0 0 0'><joint name='hinge'/><geom type='sphere' size='.1' mass='1'/></body></worldbody></mujoco>";
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(xml);byte[] saved=backend.snapshot("hinge");
            backend.rebuild(xml.replace("pos='0 0 0'","pos='0 0 2'"));
            assertThrows(IllegalArgumentException.class,()->backend.restore(saved));
        }
    }
    @Test void worldbodyFramesAndSameNameAcrossObjectNamespacesRetainModelIdentity() throws Exception {
        String framed="<mujoco><worldbody><frame name='placement' pos='0 0 2'><body name='root'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/></body></frame></worldbody></mujoco>";
        try(var backend=PhysicsBackends.create("mujoco")) {
            backend.rebuild(framed);byte[] saved=backend.snapshot("free");
            backend.rebuild(framed.replace("mass='1'","mass='3'"));assertThrows(IllegalArgumentException.class,()->backend.restore(saved));
        }
        Path attachment=directory.resolve("attached.xml");
        Files.writeString(attachment,"<mujoco><worldbody><body name='root'><joint name='hinge'/><geom type='sphere' size='.1' mass='1'/></body></worldbody><actuator><motor name='motor' joint='hinge'/></actuator></mujoco>");
        String base="<mujoco><worldbody><body name='r_motor'><freejoint name='free'/><geom type='sphere' size='.1' mass='1'/></body></worldbody></mujoco>";
        try(var backend=PhysicsBackends.create("mujoco")) {
            var models=new RobotModel[]{new RobotModel("r_",attachment,"root")};backend.rebuild(base,models);byte[] saved=backend.snapshot("r_motor");
            backend.rebuild(base.replace("mass='1'","mass='3'"),models);assertThrows(IllegalArgumentException.class,()->backend.restore(saved));
        }
        String equality="<mujoco><worldbody><body name='base'><joint name='base_joint'/><geom type='sphere' size='.1' mass='1'/></body></worldbody><equality><joint name='r_hinge' joint1='base_joint' polycoef='0 1 0 0 0'/></equality></mujoco>";
        try(var backend=PhysicsBackends.create("mujoco")) {
            var models=new RobotModel[]{new RobotModel("r_",attachment,"root")};backend.rebuild(equality,models);byte[] saved=backend.snapshot("r_hinge");
            backend.rebuild(equality.replace("polycoef='0 1 0 0 0'","polycoef='1 1 0 0 0'"),models);assertThrows(IllegalArgumentException.class,()->backend.restore(saved));
        }
    }
}
