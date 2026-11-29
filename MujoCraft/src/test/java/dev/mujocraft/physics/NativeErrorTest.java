package dev.mujocraft.physics;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeErrorTest {
    private static final String XML = """
        <mujoco><option timestep=".002"/><worldbody><body name="root" pos="0 0 2">
        <freejoint name="root_joint"/><geom type="sphere" size=".2" mass="1"/>
        </body></worldbody></mujoco>
        """;

    @Test void forcedMjuErrorIsAJavaExceptionAndNeverReturnsToMujoco() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(XML);
            var failure = assertThrows(NativePhysicsException.class,
                () -> physics.forceErrorForTest(0, "F10 forced mju_error"));
            assertEquals("F10 forced mju_error", failure.getMessage());
            physics.step(1);
            assertEquals(.002, physics.time(), 1e-15);
        }
    }

    @Test void failedStepRestoresAllIntegrationInputsAndTimeBeforeRetry() {
        try (var physics = new NativePhysicsWorld(); var reference = new NativePhysicsWorld()) {
            physics.rebuild(XML); reference.rebuild(XML);
            physics.step(20); reference.step(20);
            byte[] before = physics.snapshot(); double time = physics.time();
            physics.forceErrorForTest(1, "FactorizeHessian: F10 injected after integration");
            assertThrows(NativePhysicsException.class, () -> physics.step(1));
            assertEquals(time + .002, physics.time(), 1e-15, "Injection must happen after state actually changed");
            physics.restoreLastGoodWithRobustOptions();
            assertEquals(time, physics.time(), 1e-15);
            assertArrayEquals(before, physics.snapshot(), "Rollback must include warmstart, forces and controls");
            physics.step(1); reference.step(1);
            assertArrayEquals(reference.state("root"), physics.state("root"), 0);
        }
    }

    @Test void warningsKeepExactKindsAndLifetimeCountsAcrossRecoveryAndRebuild() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(XML);
            for (int i = 0; i < 3; i++) physics.forceWarningForTest(5); // mjWARN_BADQACC in pinned 3.8.0
            assertEquals(3, physics.warningCounts()[5]);
            physics.step(1); physics.restoreLastGoodWithRobustOptions();
            assertEquals(3, physics.warningCounts()[5]);
            physics.rebuild(XML);
            assertEquals(3, physics.warningCounts()[5]);
            physics.forceWarningForTest(1); // mjWARN_CONTACTFULL
            assertEquals(1, physics.warningCounts()[1]);
            assertEquals(0, physics.warningCounts()[4]);
            physics.step(1);
        }
    }

    @Test void forwardFailureRetainsTypedExceptionAndLatestCompletedClock() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(XML); physics.step(10);
            byte[] state = physics.snapshot();
            physics.forceErrorForTest(-1, "F10 injected mj_forward error during restore");
            assertEquals("F10 injected mj_forward error during restore",
                assertThrows(NativePhysicsException.class, () -> physics.restore(state)).getMessage());
            physics.restoreLastGoodWithRobustOptions();
            assertEquals(.020, physics.time(), 1e-15);
            assertArrayEquals(state, physics.snapshot());
        }
    }

    @Test void actualRankDeficientSparseHessianIsContained() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild("""
                <mujoco><option integrator="implicitfast"/><worldbody><geom type="plane" size="5 5 .1"/>
                <body name="root" pos="0 0 .1"><freejoint name="root_joint"/>
                <geom type="box" size=".2 .2 .2" mass="1"/></body></worldbody></mujoco>
                """);
            physics.makeSingularForTest();
            var error = assertThrows(NativePhysicsException.class, () -> physics.step(1));
            assertTrue(error.getMessage().contains("FactorizeHessian: rank-deficient sparse Hessian"), error.getMessage());
            physics.restoreLastGoodWithRobustOptions();
            physics.step(1); // PGS avoids the sparse Hessian factorization
            assertTrue(Double.isFinite(physics.time()));
        }
    }

    @Test void unstableWarningCannotSilentlyResetRootsOrClock() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(XML); physics.step(10);
            byte[] before = physics.snapshot(); double time = physics.time();
            physics.jointVelocities(new String[]{"root_joint"},new double[]{1e12,0,0,0,0,0});
            var failure=assertThrows(NativePhysicsException.class,()->physics.step(1));
            assertTrue(failure.getMessage().contains("reset prevented"),failure.getMessage());
            physics.restoreLastGoodWithRobustOptions();
            assertArrayEquals(before,physics.snapshot());
            assertEquals(time,physics.time(),0);
            assertTrue(physics.warningCounts()[4]>0,"BADQVEL remains a counted, nonfatal warning");
            physics.step(1);
            assertEquals(time+.002,physics.time(),1e-15);
        }
    }

    @Test void concurrentWorldsHaveIndependentJumpTargetsAndMessages() throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new java.util.ArrayList<Future<?>>();
            for (int thread = 0; thread < 4; thread++) {
                final int id = thread;
                futures.add(executor.submit(() -> {
                    try (var physics = new NativePhysicsWorld()) {
                        physics.rebuild(XML);
                        for (int attempt = 0; attempt < 40; attempt++) {
                            String text = "world-" + id + "-" + attempt;
                            assertEquals(text, assertThrows(NativePhysicsException.class,
                                () -> physics.forceErrorForTest(0, text)).getMessage());
                            physics.step(1);
                        }
                    }
                }));
            }
            for (var future : futures) future.get(30, TimeUnit.SECONDS);
        }
    }
}
