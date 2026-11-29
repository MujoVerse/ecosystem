package dev.mujobots.drone;

import com.google.gson.Gson;
import dev.mujobots.MujoBots;
import dev.mujocraft.api.RobotModel;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Body frame: X right, Y forward, Z up. Motors are front-left, front-right, rear-right, rear-left. */
public final class DroneModel {
    public static final double ARM = .18;
    public static final double SKID_DEPTH = .115;
    /** Lens position relative to the body origin in render axes (X right, Y up, -Z forward). */
    public static final Vec3d CAMERA_OFFSET = new Vec3d(0, -.027, -.149);
    static final double GRAVITY = 9.81;
    static final int MOTORS = 4;
    private static final String ROOT = "frame";
    private static final Profile DEFAULT = new Profile(.85, .014, .016, .026, 1040, 5.3e-6,
        .017, .035, .16, .15, .24, .006);
    private static Profile active = DEFAULT;
    private static Path modelFile;

    private DroneModel() {}

    public record Profile(double massKg, double inertiaX, double inertiaY, double inertiaZ,
                          double maxRotorRadPerSec, double thrustCoefficient, double yawMomentPerNewton,
                          double motorTimeConstantSec, double dragX, double dragY, double dragZ,
                          double angularDrag) {
        public Profile {
            if (!within(massKg, .1, 8) || !within(inertiaX, .00025, 2)
                || !within(inertiaY, .00025, 2) || !within(inertiaZ, .00025, 2)
                || 2 * Math.max(inertiaX, Math.max(inertiaY, inertiaZ)) > inertiaX + inertiaY + inertiaZ
                || !within(maxRotorRadPerSec, 100, 4000) || !within(thrustCoefficient, 1e-9, .005)
                || !within(yawMomentPerNewton, .003, .08) || !within(motorTimeConstantSec, .005, .2)
                || !within(dragX, 0, 3) || !within(dragY, 0, 3) || !within(dragZ, 0, 3)
                || !within(angularDrag, 0, .1)
                || !within(4 * thrustCoefficient * maxRotorRadPerSec * maxRotorRadPerSec / (massKg * GRAVITY), 1.4, 6)) {
                throw new IllegalArgumentException("Invalid quadrotor parameters or thrust-to-weight ratio (must be 1.4 to 6)");
            }
        }

        double maxThrust() { return thrustCoefficient * maxRotorRadPerSec * maxRotorRadPerSec; }
        private static boolean within(double value, double min, double max) { return value >= min && value <= max; }
    }

    public static Profile defaults() { return DEFAULT; }
    static Profile active() { return active; }
    public static int xSign(int rotor) { return rotor == 1 || rotor == 2 ? 1 : -1; }
    public static int forwardSign(int rotor) { return rotor < 2 ? 1 : -1; }
    public static int reactionSign(int rotor) { return rotor % 2 == 0 ? 1 : -1; }
    private static String localMotor(int rotor) { return "rotor_" + rotor; }

    static synchronized void configure(Path file) {
        if (!Files.exists(file)) return;
        try (var input = Files.newBufferedReader(file)) {
            Profile profile = new Gson().fromJson(input, Profile.class);
            if (profile == null) throw new IllegalArgumentException("Expected a drone profile object");
            active = profile;
            MujoBots.LOGGER.info("Loaded MujoBots drone profile {}", file);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("Cannot load MujoBots drone profile: " + file, failure);
        }
    }

    static synchronized RobotModel attachment(String prefix) {
        if (modelFile == null) {
            try {
                modelFile = Files.createTempFile("mujobots-quadrotor-", ".xml");
                modelFile.toFile().deleteOnExit();
                Files.writeString(modelFile, mjcf(active));
            } catch (IOException failure) {
                modelFile = null;
                throw new UncheckedIOException("Cannot extract quadrotor MJCF", failure);
            }
        }
        return new RobotModel(prefix, modelFile, ROOT);
    }

    static String[] motors(RobotModel model) {
        String[] motors = new String[MOTORS];
        for (int i = 0; i < MOTORS; i++) motors[i] = model.qualified(localMotor(i));
        return motors;
    }

    static String mjcf(Profile profile) {
        var xml = new StringBuilder("""
            <mujoco model="mujobots_quadrotor">
              <worldbody>
                <body name="frame">
                  <freejoint name="root"/>
                  <inertial pos="0 0 0" mass="%s" diaginertia="%s %s %s"/>
                  <geom name="hull" type="box" size=".083 .121 .034" friction=".65 .005 .0001"/>
                  <geom name="camera_housing" type="box" pos="0 .135 -.027" size=".02 .016 .02"/>
                  <geom name="skid_left" type="box" pos="-.075 0 -.1" size=".02 .135 .015" friction=".8 .005 .0001"/>
                  <geom name="skid_right" type="box" pos=".075 0 -.1" size=".02 .135 .015" friction=".8 .005 .0001"/>
            """.formatted(profile.massKg(), profile.inertiaX(), profile.inertiaY(), profile.inertiaZ()));
        for (int i = 0; i < MOTORS; i++) {
            double x = ARM * xSign(i), y = ARM * forwardSign(i);
            xml.append("""
                  <geom name="arm_%s" type="capsule" fromto="0 0 0 %s %s 0" size=".018"/>
                  <geom name="guard_%s" type="cylinder" pos="%s %s .024" size=".086 .009"/>
                  <site name="hub_%s" pos="%s %s .024"/>
                """.formatted(i, x, y, i, x, y, i, x, y));
        }
        xml.append("</body></worldbody><actuator>\n");
        for (int i = 0; i < MOTORS; i++) {
            xml.append("""
                <motor name="%s" site="hub_%s" gear="0 0 1 0 0 %s" ctrllimited="true" ctrlrange="0 %s"/>
                """.formatted(localMotor(i), i, reactionSign(i) * profile.yawMomentPerNewton(), profile.maxThrust()));
        }
        return xml.append("</actuator></mujoco>").toString();
    }
}
