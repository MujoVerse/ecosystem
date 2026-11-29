package dev.mujocraft.vs;

import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.physics.PhysicsBackends;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Physics-thread-only contact solve. VS remains authoritative for the ship. */
public final class ContactScene implements AutoCloseable {
    public record ShipFrame(Vector3dc position, Quaterniondc rotation, Vector3dc linearVelocity,
                            Vector3dc angularVelocity, Vector3dc centerOfMass, double mass,
                            Matrix3dc inertia) {}
    /** A free MuJoCo box: half extent (m) and mass (kg). */
    public record BodySpec(double halfExtent, double mass) {}
    public record Result(List<double[]> bodyStates, byte[] integrationState, double[] force, double[] torque, int substeps) {
        public double[] probeState() { return bodyStates.get(0); }
    }

    /** All body joints share this prefix, so one snapshot captures every MuJoCo body of the scene. */
    public static final String SNAPSHOT_PREFIX = "probe";
    public static final BodySpec DEFAULT_PROBE = new BodySpec(0.25, 40);
    // Collision groups: ship proxy <-> bodies, ground <-> bodies, bodies <-> bodies; never proxy <-> ground
    // (VS already handles ship/terrain contact, so that pair must not feed back a force).
    private static final String PROXY_GROUP = "contype='1' conaffinity='1'";
    private static final String GROUND_GROUP = "contype='2' conaffinity='2'";
    private static final String BODY_GROUP = "contype='3' conaffinity='3'";

    private final PhysicsBackend nativeWorld = PhysicsBackends.create(PhysicsBackends.MUJOCO);
    private final int bodyCount;

    public static String bodyName(int index) { return SNAPSHOT_PREFIX + index; }

    /** Boxes are MC ship axes: center xyz, half extent xyz, relative to the ship COM. */
    public ContactScene(List<double[]> boxes, ShipFrame frame, double[] probeState) {
        this(boxes, frame, List.of(DEFAULT_PROBE), List.of(probeState), null, 0, Double.NaN);
    }

    public ContactScene(List<double[]> boxes, ShipFrame frame, double[] probeState, byte[] integrationState, double time) {
        this(boxes, frame, List.of(DEFAULT_PROBE), List.of(probeState), integrationState, time, Double.NaN);
    }

    /**
     * @param groundZ MuJoCo-frame height of an optional static terrain plane; NaN for none
     */
    public ContactScene(List<double[]> boxes, ShipFrame frame, List<BodySpec> bodies, List<double[]> states,
                        byte[] integrationState, double time, double groundZ) {
        if (bodies.isEmpty() || bodies.size() != states.size()) throw new IllegalArgumentException("Each MuJoCo body needs one state");
        bodyCount = bodies.size();
        StringBuilder xml = new StringBuilder("<mujoco><option timestep='0.002' gravity='0 0 -9.81' integrator='implicitfast'/>");
        xml.append("<default><geom friction='0.8 0.005 0.0001' solref='0.008 1'/></default><worldbody>");
        if (Double.isFinite(groundZ)) {
            xml.append("<geom name='terrain' type='plane' size='0 0 1' pos='0 0 ").append(number(groundZ))
                .append("' ").append(GROUND_GROUP).append("/>");
        }
        // A finite-inertia proxy is reset from VS once per VS physics frame. Its transient
        // motion lets contact use the actual ship mass instead of an infinite-mass platform.
        xml.append("<body name='vs_proxy' gravcomp='1'><freejoint name='vs_proxy_root'/>");
        Matrix3dc i = frame.inertia();
        xml.append("<inertial pos='0 0 0' mass='").append(number(frame.mass())).append("' fullinertia='")
            .append(numbers(i.m00(), i.m22(), i.m11(), -i.m20(), i.m10(), -i.m21())).append("'/>");
        for (double[] box : boxes) {
            xml.append("<geom type='box' ").append(PROXY_GROUP).append(" pos='").append(numbers(box[0], -box[2], box[1]))
                .append("' size='").append(numbers(box[3], box[5], box[4])).append("'/>");
        }
        xml.append("</body>");
        for (int index = 0; index < bodyCount; index++) {
            BodySpec body = bodies.get(index);
            if (!(body.halfExtent() > 0) || !(body.mass() > 0)) throw new IllegalArgumentException("Invalid MuJoCo body " + body);
            String half = number(body.halfExtent());
            xml.append("<body name='").append(bodyName(index)).append("'><freejoint name='").append(bodyName(index))
                .append("_root'/><geom type='box' ").append(BODY_GROUP).append(" size='").append(half).append(' ')
                .append(half).append(' ').append(half).append("' mass='").append(number(body.mass())).append("'/></body>");
        }
        xml.append("</worldbody></mujoco>");
        try {
            nativeWorld.rebuild(xml.toString());
            for (int index = 0; index < bodyCount; index++) nativeWorld.setState(bodyName(index), states.get(index));
            if (integrationState != null) nativeWorld.restore(integrationState);
            nativeWorld.time(time);
        } catch (RuntimeException error) {
            nativeWorld.close();
            throw error;
        }
    }

    /**
     * Instantaneous impulse on one body.
     * @param impulse N·s in Minecraft world axes
     * @param point   hit point in Minecraft axes, relative to the scene anchor
     */
    public void impulseAt(int body, double[] impulse, double[] point) {
        if (body < 0 || body >= bodyCount) return;
        nativeWorld.impulseAt(bodyName(body), Frames.toMujoco(impulse[0], impulse[1], impulse[2]),
            Frames.toMujoco(point[0], point[1], point[2]));
    }

    /** Return average world-space force/torque ON the VS ship over exactly delta seconds. */
    public Result step(ShipFrame frame, double delta) {
        if (!(delta > 0) || !Double.isFinite(delta)) {
            throw new IllegalArgumentException("VS supplied invalid physics timestep: " + delta);
        }
        int count = (int) Math.ceil(delta / 0.002);
        double dt = delta / count;
        nativeWorld.timestep(dt);

        // Use COM as proxy origin. Transform velocities in the exact same coordinate basis.
        double[] p = Frames.toMujoco(frame.position().x(), frame.position().y(), frame.position().z());
        Quaterniondc q = frame.rotation();
        double[] rotation = Frames.quaternionToMujoco(q.w(), q.x(), q.y(), q.z());
        double[] v = Frames.toMujoco(frame.linearVelocity().x(), frame.linearVelocity().y(), frame.linearVelocity().z());
        Vector3d omegaLocal = new Quaterniond(q).conjugate().transform(frame.angularVelocity(), new Vector3d());
        double[] omega = Frames.toMujoco(omegaLocal.x, omegaLocal.y, omegaLocal.z);
        nativeWorld.setState("vs_proxy", new double[] {
            p[0], p[1], p[2], rotation[0], rotation[1], rotation[2], rotation[3],
            v[0], v[1], v[2], omega[0], omega[1], omega[2]
        });

        double[] impulse = new double[6];
        for (int step = 0; step < count; step++) {
            nativeWorld.step(1);
            double[] wrench = nativeWorld.contactWrench("vs_proxy");
            for (int axis = 0; axis < 6; axis++) impulse[axis] += wrench[axis] * dt;
        }
        double[] force = Frames.toMinecraft(impulse[0] / delta, impulse[1] / delta, impulse[2] / delta);
        double[] torque = Frames.toMinecraft(impulse[3] / delta, impulse[4] / delta, impulse[5] / delta);
        return new Result(bodyStates(), nativeWorld.snapshot(SNAPSHOT_PREFIX), force, torque, count);
    }

    public double[] probeState() { return nativeWorld.state(bodyName(0)); }

    public List<double[]> bodyStates() {
        List<double[]> states = new ArrayList<>(bodyCount);
        for (int index = 0; index < bodyCount; index++) states.add(nativeWorld.state(bodyName(index)));
        return states;
    }

    private static String number(double value) { return String.format(Locale.ROOT, "%.17g", value); }
    private static String numbers(double... values) {
        StringBuilder text = new StringBuilder();
        for (double value : values) {
            if (!text.isEmpty()) text.append(' ');
            text.append(number(value));
        }
        return text.toString();
    }

    @Override public void close() { nativeWorld.close(); }
}
