package dev.mujobots.drone;

import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.Arrays;

import static dev.mujobots.drone.DroneModel.*;

/** Computes forces, never positions. Input state follows PhysicsBackend's ENU free-root convention. */
public final class Quadrotor {
    public enum Mode { OFF, ASSIST, ACRO, LAND, RAW }
    public record Stick(double forward, double right, double vertical, double yawRight) {
        public static final Stick ZERO = new Stick(0, 0, 0, 0);
        public Stick {
            if (!axis(forward) || !axis(right) || !axis(vertical) || !axis(yawRight))
                throw new IllegalArgumentException("Stick axes must be finite and in [-1, 1]");
        }
        private static boolean axis(double v) { return v >= -1 && v <= 1; }
    }

    private final DroneModel.Profile profile;
    private final double[] requested = new double[MOTORS], omega = new double[MOTORS], thrust = new double[MOTORS];
    private final double[] wrench = new double[6];
    private final Quaterniond attitude = new Quaterniond(), error = new Quaterniond(), inverseAttitude = new Quaterniond();
    private final Vector3d direction = new Vector3d(), force = new Vector3d(), moment = new Vector3d();
    private Mode mode = Mode.OFF;
    private Stick stick = Stick.ZERO;
    private double holdX, holdY, holdZ, heading, throttle;
    private boolean recapture, translating;
    private int rawSteps;

    public Quadrotor(DroneModel.Profile profile) { this.profile = profile; }
    public Mode mode() { return mode; }
    public double rotorSpeed(int rotor) { return omega[rotor]; }
    public double rotorTarget(int rotor) { return requested[rotor]; }
    public double rotorThrust(int rotor) { return thrust[rotor]; }
    double[] thrust() { return thrust; }
    double[] wrench() { return wrench; }

    public void pilot(Stick value) {
        stick = value;
        if (mode == Mode.OFF && value.vertical() > 0) {
            mode = Mode.ASSIST;
            recapture = true;
        }
    }

    public boolean toggleAcro() {
        if (mode == Mode.ACRO) {
            mode = Mode.ASSIST;
            recapture = true;
        } else if (mode == Mode.ASSIST) {
            throttle = Arrays.stream(thrust).sum() / (MOTORS * profile.maxThrust());
            mode = Mode.ACRO;
        } else return false;
        return true;
    }

    public void land() {
        if (mode == Mode.ASSIST || mode == Mode.ACRO) {
            mode = Mode.LAND;
            recapture = true;
        }
        stick = Stick.ZERO;
    }

    public void off() {
        mode = Mode.OFF;
        stick = Stick.ZERO;
        Arrays.fill(requested, 0);
    }

    /** A pulse of independently specified rotor speeds with no attitude or altitude controller. */
    public void raw(double[] fraction, int steps) {
        if (fraction.length != MOTORS || steps <= 0) throw new IllegalArgumentException("Invalid rotor pulse");
        for (double f : fraction) if (!(f >= 0 && f <= 1))
            throw new IllegalArgumentException("Rotor speed fractions must be finite and in [0, 1]");
        for (int i = 0; i < MOTORS; i++) requested[i] = fraction[i] * profile.maxRotorRadPerSec();
        rawSteps = steps;
        mode = Mode.RAW;
        stick = Stick.ZERO;
    }

    void step(double[] s, double dt) {
        attitude.set(s[4], s[5], s[6], s[3]);
        switch (mode) {
            case OFF -> Arrays.fill(requested, 0);
            case RAW -> { if (rawSteps-- == 0) off(); }
            case ASSIST, LAND -> assisted(s, dt);
            case ACRO -> {
                throttle = Math.clamp(throttle + stick.vertical() * .52 * dt, 0, 1);
                mix(throttle * MOTORS * profile.maxThrust(),
                    profile.inertiaX() * 15 * (-2.8 * stick.forward() - s[10]),
                    profile.inertiaY() * 15 * (2.8 * stick.right() - s[11]),
                    profile.inertiaZ() * 10 * (-1.9 * stick.yawRight() - s[12]));
            }
        }
        double alpha = -Math.expm1(-dt / profile.motorTimeConstantSec());
        for (int i = 0; i < MOTORS; i++) {
            omega[i] += alpha * (requested[i] - omega[i]);
            thrust[i] = profile.thrustCoefficient() * omega[i] * omega[i];
        }
        attitude.transformInverse(force.set(s[7], s[8], s[9]));
        force.set(-profile.dragX() * Math.abs(force.x) * force.x, -profile.dragY() * Math.abs(force.y) * force.y,
            -profile.dragZ() * Math.abs(force.z) * force.z);
        attitude.transform(force);
        attitude.transform(moment.set(s[10], s[11], s[12]).mul(-profile.angularDrag()));
        wrench[0] = force.x; wrench[1] = force.y; wrench[2] = force.z;
        wrench[3] = moment.x; wrench[4] = moment.y; wrench[5] = moment.z;
    }

    private void assisted(double[] s, double dt) {
        if (recapture) {
            holdX = s[0]; holdY = s[1]; holdZ = s[2];
            attitude.transform(direction.set(0, 1, 0));
            heading = Math.atan2(-direction.x, direction.y);
            recapture = false;
            translating = false;
        }
        heading = Math.IEEEremainder(heading - 1.2 * stick.yawRight() * dt, Math.TAU);
        double vx, vy, vz;
        if (stick.forward() != 0 || stick.right() != 0) {
            double scale = 4.5 / Math.max(1, Math.hypot(stick.forward(), stick.right()));
            double cos = Math.cos(heading), sin = Math.sin(heading);
            vx = scale * (stick.right() * cos - stick.forward() * sin);
            vy = scale * (stick.right() * sin + stick.forward() * cos);
            translating = true;
        } else {
            if (translating) {
                // Capture a braking point a short way ahead instead of pulling back immediately.
                holdX = s[0] + .27 * s[7]; holdY = s[1] + .27 * s[8];
                translating = false;
            }
            vx = Math.clamp(.8 * (holdX - s[0]), -3, 3);
            vy = Math.clamp(.8 * (holdY - s[1]), -3, 3);
        }
        if (mode == Mode.LAND) vz = -.75;
        else if (stick.vertical() != 0) {
            vz = stick.vertical() * 2.5;
            holdZ = s[2];
        } else vz = Math.clamp(2 * (holdZ - s[2]), -2.5, 2.5);

        double ax = 2.4 * (vx - s[7]), ay = 2.4 * (vy - s[8]);
        double lateral = Math.min(1, 5.0 / Math.max(5.0, Math.hypot(ax, ay)));
        double az = GRAVITY + Math.clamp(3.6 * (vz - s[9]), -5.5, 8.0);
        direction.set(ax * lateral, ay * lateral, az);
        double lift = profile.massKg() * direction.length();
        direction.normalize();
        error.rotationTo(0, 0, 1, direction.x, direction.y, direction.z).rotateZ(heading);
        // Use the shortest body-frame attitude error; unlike an up-vector cross product it
        // can recover from an inverted Acro handoff without an equilibrium at 180 degrees.
        attitude.conjugate(inverseAttitude).mul(error);
        double k = Math.copySign(2, inverseAttitude.w);
        mix(lift, profile.inertiaX() * (62 * k * inverseAttitude.x - 11 * s[10]),
            profile.inertiaY() * (62 * k * inverseAttitude.y - 11 * s[11]),
            profile.inertiaZ() * (19 * k * inverseAttitude.z - 6 * s[12]));
    }

    private void mix(double lift, double tx, double ty, double tz) {
        // X torque = y*T, Y torque = -x*T; alternating reaction torques balance equal thrust.
        double min = 0, max = 0;
        for (int i = 0; i < MOTORS; i++) {
            double delta = (forwardSign(i) * tx / ARM - xSign(i) * ty / ARM
                + reactionSign(i) * tz / profile.yawMomentPerNewton()) * .25;
            requested[i] = delta;
            min = Math.min(min, delta);
            max = Math.max(max, delta);
        }
        // Preserve differential authority under clipping; shift collective first, then scale.
        double peak = profile.maxThrust(), scale = Math.min(1, peak / Math.max(peak, max - min));
        double base = Math.clamp(lift * .25, -min * scale, Math.max(-min * scale, peak - max * scale));
        for (int i = 0; i < MOTORS; i++)
            requested[i] = Math.sqrt(Math.clamp(base + scale * requested[i], 0, peak) / profile.thrustCoefficient());
    }
}
