package dev.mujocraft.physics;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static dev.mujocraft.physics.PhysicsBackend.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reusable contract suite: subclass and supply one factory. Unsupported operations are tested too. */
public abstract class BackendConformance {
    protected abstract PhysicsBackend create();
    static final String SCENE = """
        <mujoco><option timestep='.002' gravity='0 0 0'/><worldbody>
          <body name='root' pos='1 2 3'><freejoint name='free'/><geom type='sphere' size='.1' mass='2'/><site name='imu'/>
            <body name='ball_body' pos='0 0 .4'><joint name='ball' type='ball'/><geom type='sphere' size='.1' mass='1'/>
              <body name='slide_body' pos='0 0 .4'><joint name='slide' type='slide' axis='1 0 0'/><geom type='sphere' size='.1' mass='1'/>
                <body name='arm' pos='0 0 .4'><joint name='hinge'/><geom type='sphere' size='.1' mass='1'/></body>
              </body>
            </body>
          </body></worldbody><actuator><motor name='drive' joint='hinge'/></actuator>
          <sensor><jointpos name='encoder' joint='hinge'/><jointvel name='speed' joint='hinge'/><gyro name='gyro' site='imu'/>
            <accelerometer name='acceleration' site='imu'/><framepos name='position' objtype='body' objname='root'/></sensor>
        </mujoco>
        """;
    private PhysicsBackend scene() { PhysicsBackend backend=create();backend.rebuild(SCENE);return backend; }
    @Test void namedMixedLayoutDescribesEveryPackedOffsetAndWidth() {
        try(var backend=scene()) {
            var layout=backend.jointLayout(new String[]{"hinge","free","ball","slide"});
            assertEquals(Arrays.asList(JointType.HINGE,JointType.FREE,JointType.BALL,JointType.SLIDE),layout.stream().map(JointLayout::type).toList());
            assertEquals(Arrays.asList(1,7,4,1),layout.stream().map(JointLayout::qposDimension).toList());
            assertEquals(Arrays.asList(1,6,3,1),layout.stream().map(JointLayout::qvelDimension).toList());
            assertEquals(Arrays.asList(0,1,8,12),layout.stream().map(JointLayout::qposOffset).toList());
            assertEquals(Arrays.asList(0,1,7,10),layout.stream().map(JointLayout::qvelOffset).toList());
            assertEquals(13,backend.jointPositions(new String[]{"hinge","free","ball","slide"}).length);
            assertEquals(11,backend.jointVelocities(new String[]{"hinge","free","ball","slide"}).length);
        }
    }
    @Test void namedReadsAndWritesAreIndependentAndNormalizeWxyz() {
        try(var backend=scene()) {
            String[] names={"slide","hinge"};backend.jointPositions(names,new double[]{.3,-.2});
            assertArrayEquals(new double[]{-.2,.3},backend.jointPositions(new String[]{"hinge","slide"}),0);
            backend.jointVelocities(names,new double[]{.4,-.5});
            assertArrayEquals(new double[]{.4,-.5},backend.jointVelocities(names),0);
            backend.controls(new String[]{"drive"},new double[]{.125});assertEquals(.125,backend.controls(new String[]{"drive"})[0]);
            backend.jointPositions(new String[]{"free"},new double[]{1,2,3,2,0,0,0});
            assertArrayEquals(new double[]{1,2,3,1,0,0,0},backend.bodyPoses(new String[]{"root"}),1e-12);
        }
    }
    @Test void sceneClockAndFreeRootStateHaveExplicitUnits() {
        try(var backend=scene()) {
            backend.time(7);backend.timestep(.001);
            backend.setState("root",new double[]{1,2,3,1,0,0,0,.25,0,0,0,0,0});
            assertEquals(.25,backend.bodyVelocity("root")[0],1e-12);
            backend.step(10);assertEquals(7.01,backend.time(),1e-12);assertEquals(1.0025,backend.state("root")[0],1e-9);
            assertThrows(IllegalArgumentException.class,()->backend.timestep(0));
        }
    }
    @Test void declaredSensorTypesWorkAndOtherSensorsFailExplicitly() {
        try(var backend=scene()) {
            backend.jointPositions(new String[]{"hinge"},new double[]{.4});
            assertEquals(SensorType.JOINT_POSITION,backend.sensorType("encoder"));
            assertEquals(SensorType.JOINT_VELOCITY,backend.sensorType("speed"));
            assertArrayEquals(new double[]{.4},backend.sensor("encoder"),1e-12);
            backend.jointVelocities(new String[]{"hinge"},new double[]{.6});
            assertArrayEquals(new double[]{.6},backend.sensor("speed"),1e-12);
            for(String name:new String[]{"gyro","acceleration","position"}) {
                if(backend.sensorTypes().contains(backend.sensorType(name)))assertEquals(3,backend.sensor(name).length);
                else assertThrows(UnsupportedOperationException.class,()->backend.sensor(name));
            }
        }
    }
    @Test void snapshotRoundTripIsOpaqueDeterministicAndLeavesClockAlone() {
        try(var backend=scene()) {
            backend.controls(new String[]{"drive"},new double[]{.2});
            byte[] saved=backend.snapshot();assertArrayEquals(saved,backend.snapshot());
            double[] original=backend.state("root");
            backend.jointPositions(new String[]{"hinge"},new double[]{.5});backend.step(3);double time=backend.time();
            backend.restore(saved);assertArrayEquals(original,backend.state("root"),0);assertEquals(time,backend.time());
            assertEquals(0,backend.jointPositions(new String[]{"hinge"})[0]);assertEquals(.2,backend.controls(new String[]{"drive"})[0]);
        }
    }
    @Test void differentBackendModelAndMalformedSnapshotsFailBeforeMutation() {
        try(var backend=scene()) {
            byte[] before=backend.snapshot();
            var models=ModelVersions.read(SCENE,new dev.mujocraft.api.RobotModel[0]).all();
            byte[] other=BackendSnapshot.encode("another-engine",models,new byte[0]);
            assertTrue(assertThrows(IllegalArgumentException.class,()->backend.restore(other)).getMessage().contains("backend"));
            assertThrows(IllegalArgumentException.class,()->backend.restore(new byte[]{1,2,3}));
            assertArrayEquals(before,backend.snapshot());
            backend.rebuild(SCENE.replace("mass='2'","mass='3'"));
            assertTrue(assertThrows(IllegalArgumentException.class,()->backend.restore(before)).getMessage().contains("model version"));
        }
    }
    @Test void unsupportedContactsAndSupportedWorldWrenchesHaveExplicitResults() {
        try(var backend=scene()) {
            if(backend.capabilities().contains(Capability.CONTACT_WRENCH))assertArrayEquals(new double[6],backend.contactWrench("root"),0);
            else assertThrows(UnsupportedOperationException.class,()->backend.contactWrench("root"));
            if(backend.capabilities().contains(Capability.CONTACT_WRENCH_BETWEEN))assertArrayEquals(new double[6],backend.contactWrenchBetween("root","world"),0);
            else assertThrows(UnsupportedOperationException.class,()->backend.contactWrenchBetween("root","world"));
            if(backend.capabilities().contains(Capability.EXTERNAL_WRENCH)) {
                backend.externalWrench("root",new double[]{10,0,0,0,0,0});backend.step(10);assertTrue(backend.bodyVelocity("root")[0]>0);
                backend.externalWrench("root",new double[6]);
            } else assertThrows(UnsupportedOperationException.class,()->backend.externalWrench("root",new double[6]));
        }
    }
    @Test void impulsesAreDeclaredOrThrowWithoutChangingEngines() {
        try(var backend=scene()) {
            String id=backend.id();
            if(backend.capabilities().contains(Capability.IMPULSE)) {backend.impulse("root",1,0,0);assertTrue(backend.bodyVelocity("root")[0]>0);}
            else assertThrows(UnsupportedOperationException.class,()->backend.impulse("root",1,0,0));
            if(backend.capabilities().contains(Capability.IMPULSE_AT)) {
                backend.impulseAt("root",new double[]{1,0,0},new double[]{1,2,3.5});
                assertTrue(Arrays.stream(backend.bodyVelocity("root")).anyMatch(x->Math.abs(x)>0));
            } else assertThrows(UnsupportedOperationException.class,()->backend.impulseAt("root",new double[]{1,0,0},new double[]{1,2,3}));
            assertEquals(id,backend.id());
        }
    }
    @Test void unknownNamesBadWidthsAndClosedWorldsFailClearly() {
        var backend=scene();
        assertThrows(IllegalArgumentException.class,()->backend.jointLayout(new String[]{"absent"}));
        assertThrows(IllegalArgumentException.class,()->backend.jointPositions(new String[]{"hinge"},new double[]{1,2}));
        assertThrows(IllegalArgumentException.class,()->backend.bodyPoses(new String[]{"absent"}));
        assertThrows(IllegalArgumentException.class,()->backend.sensor("absent"));
        backend.close();backend.close();assertThrows(IllegalStateException.class,()->backend.step(1));
    }
}
