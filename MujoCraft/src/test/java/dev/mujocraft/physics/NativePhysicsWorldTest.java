package dev.mujocraft.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativePhysicsWorldTest {
    private static String scene(boolean floor, boolean second) {
        return "<mujoco><option timestep='0.002' gravity='0 0 " + (floor ? "-9.81" : "0")
            + "'/><worldbody>" + (floor ? "<geom type='box' size='5 5 .5' pos='0 0 -.5'/>" : "")
            + "<body name='a' pos='-1 0 " + (floor ? "3" : "0")
            + "'><freejoint name='ja'/><geom type='box' size='.5 .5 .5' mass='2'/></body>"
            + (second ? "<body name='b' pos='.5 0 0'><freejoint name='jb'/><geom type='box' size='.5 .5 .5' mass='2'/></body>" : "")
            + "</worldbody></mujoco>";
    }

    @Test void realGravityAndGroundContact() {
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene(true, false));
            physics.step(200);
            assertEquals(3 - .5 * 9.81 * .4 * .4, physics.state("a")[2], .01);
            physics.step(1300);
            assertEquals(.5, physics.state("a")[2], .015);
            assertTrue(Math.abs(physics.state("a")[9]) < .01);
        }
    }

    @Test void survivingStateAndMomentumRemainAfterRebuild() {
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene(false, false));
            physics.impulse("a", 2, 0, 0);
            physics.step(50);
            double[] before = physics.state("a");
            physics.rebuild(scene(false, true));
            assertArrayEquals(before, physics.state("a"), 1e-12);
            assertEquals(1, physics.state("a")[7], 1e-12);
        }
    }

    @Test void failedRebuildLeavesOldWorldUsableAndCloseIsIdempotent() {
        var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO);
        physics.rebuild(scene(false, false));
        double[] before = physics.state("a");
        assertThrows(IllegalArgumentException.class, () -> physics.rebuild("<mujoco><invalid/></mujoco>"));
        assertArrayEquals(before, physics.state("a"), 1e-12);
        physics.step(1);
        physics.close(); physics.close();
        assertThrows(IllegalStateException.class, () -> physics.step(1));
    }

    @Test void twoBodiesExchangeMomentumInOneScene() {
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(scene(false, true));
            physics.impulse("a", 5, 0, 0);
            physics.step(200);
            assertTrue(physics.state("b")[7] > .5, "The second body must respond to actual contact");
            assertEquals(2.5, physics.state("a")[7] + physics.state("b")[7], .02);
        }
    }

    @Test void cachedBindingsFollowNameArrayMutationAndSceneRebuild() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(scene(false, true));
            String[] names = {"ja"};
            assertEquals(-1, physics.jointPositions(names)[0], 0);
            names[0] = "jb";
            assertEquals(.5, physics.jointPositions(names)[0], 0);
            physics.rebuild(scene(false, true));
            assertEquals(.5, physics.jointPositions(names)[0], 0);
            assertThrows(IllegalArgumentException.class, () -> physics.rebuild("<mujoco><invalid/></mujoco>"));
            assertEquals(.5, physics.jointPositions(names)[0], 0);
            names[0] = "missing";
            assertThrows(IllegalArgumentException.class, () -> physics.jointPositions(names));
            names[0] = "ja";
            assertEquals(-1, physics.jointPositions(names)[0], 0);
        }
    }
}
