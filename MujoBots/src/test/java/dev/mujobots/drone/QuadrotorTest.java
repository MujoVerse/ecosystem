package dev.mujobots.drone;

import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.NativePhysicsWorld;
import dev.mujocraft.physics.SceneXml;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class QuadrotorTest {
    private static final DroneModel.Profile PROFILE = DroneModel.defaults();
    private static final double DT = .002;
    private static final double[] UPRIGHT = {0, 0, 20, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0};

    @Test void finiteStickAndRawBoundaries() {
        var flight = new Quadrotor(PROFILE);
        assertThrows(IllegalArgumentException.class, () -> new Quadrotor.Stick(Double.NaN, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> flight.raw(new double[]{0, 0, 0, 2}, 1));
        assertThrows(IllegalArgumentException.class, () -> flight.raw(new double[]{1, 1, 1, 1}, 0));
        assertFalse(new DronePackets.Input(1, DronePackets.Input.FLY, (byte) -128, (byte) 0, (byte) 0, (byte) 0).valid());
    }

    @Test void motorLagAndSquaredThrustAreObservableAndPulseStops() {
        var flight = new Quadrotor(PROFILE);
        flight.raw(new double[]{.7, .35, 0, 0}, 1);
        flight.step(UPRIGHT, DT);
        double expected = .7 * PROFILE.maxRotorRadPerSec() * -Math.expm1(-DT / PROFILE.motorTimeConstantSec());
        assertEquals(expected, flight.rotorSpeed(0), 1e-10);
        assertEquals(4, flight.rotorThrust(0) / flight.rotorThrust(1), 1e-10);
        assertEquals(0, flight.rotorThrust(2));
        flight.step(UPRIGHT, DT);
        assertEquals(Quadrotor.Mode.OFF, flight.mode());
        assertEquals(0, flight.rotorTarget(0));
        assertTrue(flight.rotorSpeed(0) < expected && flight.rotorSpeed(0) > 0, "Unpowered rotors coast");
    }

    @Test void equalMotorsLiftWithoutRotatingAndOneMotorAppliesThreeTorques() {
        try (var sim = new Scene(UPRIGHT)) {
            sim.flight.raw(new double[]{.8, .8, .8, .8}, 300);
            var state = sim.run(300);
            assertTrue(state[9] > 2, "Four equal motors must accelerate the native free body up");
            for (int i = 10; i < 13; i++) assertEquals(0, state[i], 1e-8);
        }
        try (var sim = new Scene(UPRIGHT)) {
            sim.flight.raw(new double[]{.8, 0, 0, 0}, 60);
            var state = sim.run(60);
            assertTrue(state[10] > .1 && state[11] > .1 && state[12] > .025,
                () -> "Front-left torque signs must come from site lever arm and reaction: " + Arrays.toString(state));
        }
    }

    @Test void rotorThrustRotatesWithTheBodyAndDoesNotCancelGravity() {
        double[] tipped = UPRIGHT.clone();
        tipped[3] = tipped[4] = Math.sqrt(.5);
        try (var sim = new Scene(tipped)) {
            sim.physics.controls(sim.motors, new double[]{3, 3, 3, 3});
            sim.physics.step(1);
            var state = sim.state();
            assertEquals(-12 / PROFILE.massKg() * DT, state[8], 1e-8);
            assertEquals(-DroneModel.GRAVITY * DT, state[9], 1e-8);
        }
    }

    @Test void assistCanClimbTravelAndHoverAndAcroBanksTheBody() {
        try (var sim = new Scene(UPRIGHT)) {
            sim.flight.pilot(new Quadrotor.Stick(0, 0, 1, 0));
            double[] climbed = sim.run(900);
            assertTrue(climbed[2] > UPRIGHT[2] + 2.5);
            sim.flight.pilot(new Quadrotor.Stick(1, 0, 0, 0));
            double[] moved = sim.run(900);
            assertTrue(moved[1] > climbed[1] + 4);
            sim.flight.pilot(Quadrotor.Stick.ZERO);
            double[] held = sim.run(1400);
            assertTrue(Math.hypot(held[7], held[8]) < .18 && Math.abs(held[9]) < .12,
                () -> Arrays.toString(held));
            double[] settled = sim.run(800);
            assertTrue(Math.hypot(settled[7], settled[8]) < .05 && Math.abs(settled[9]) < .05);
            assertTrue(sim.flight.toggleAcro());
            sim.flight.pilot(new Quadrotor.Stick(0, 1, 0, 0));
            double[] banking = sim.run(160);
            assertTrue(banking[11] > 1 && Math.abs(banking[5]) > .12, "Acro commands roll rate, not a target position");
        }
    }

    private static final class Scene implements AutoCloseable {
        final NativePhysicsWorld physics = new NativePhysicsWorld();
        final Quadrotor flight = new Quadrotor(PROFILE);
        final String body;
        final String[] motors;

        Scene(double[] startingState) {
            var model = DroneModel.attachment("sim_");
            body = model.qualified(model.rootBody());
            motors = DroneModel.motors(model);
            physics.rebuild(SceneXml.build(List.of(), List.of()), new RobotModel[]{model});
            physics.setState(body, startingState);
        }

        double[] state() { return physics.state(body); }
        double[] run(int steps) {
            for (int i = 0; i < steps; i++) {
                flight.step(state(), DT);
                physics.controls(motors, flight.thrust());
                physics.externalWrench(body, flight.wrench());
                physics.step(1);
            }
            return state();
        }

        @Override public void close() { physics.close(); }
    }
}
