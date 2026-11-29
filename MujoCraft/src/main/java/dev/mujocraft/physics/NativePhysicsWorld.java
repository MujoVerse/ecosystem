package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Owns one native scene. All access belongs to its owner thread. Coordinates use MuJoCo's basis. */
public final class NativePhysicsWorld implements PhysicsBackend {
    static { NativeLoader.load(); }
    private long handle = nCreate();
    private ModelVersions models;
    private MjcfLayout layout;
    private List<ColliderGeometry> colliders;
    private record BindingKey(int kind, List<String> names) {}
    private final java.util.Map<BindingKey, Integer> bindings = new java.util.HashMap<>();
    private int binding(int kind, String[] names) {
        var key = new BindingKey(kind, List.of(names)); // copies contents; callers may mutate their array
        return bindings.computeIfAbsent(key, k -> nBind(openHandle(), kind, names));
    }
    private static final String[] WARNING_NAMES = {"INERTIA", "CONTACTFULL", "CNSTRFULL",
        "BADQPOS", "BADQVEL", "BADQACC", "BADCTRL", "CALLBACK", "CONVEX_FALLBACK"};
    private long[] lastWarnings = new long[WARNING_NAMES.length];
    private final boolean[] reportedWarnings = new boolean[WARNING_NAMES.length];

    public static String version() { return nVersion(); }
    @Override public String id() { return PhysicsBackends.MUJOCO; }
    @Override public String engineVersion() { return version(); }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.values()); }
    @Override public Set<SensorType> sensorTypes() { return Set.of(SensorType.values()); }
    @Override public SensorType sensorType(String name) { openHandle(); return compiledLayout().sensorType(name); }
    @Override public List<JointLayout> jointLayout(String[] names) {
        openHandle(); return compiledLayout().joints(names);
    }
    private MjcfLayout compiledLayout() {
        if (layout == null) throw new IllegalStateException("MuJoCo world has no compiled scene");
        return layout;
    }
    public void rebuild(String xml) { rebuild(xml, new RobotModel[0]); }
    public void rebuild(String xml, RobotModel[] attachments) {
        Objects.requireNonNull(xml, "xml");
        String[] paths = new String[attachments.length], roots = new String[attachments.length], prefixes = new String[attachments.length];
        for (int i = 0; i < attachments.length; i++) {
            RobotModel model = Objects.requireNonNull(attachments[i], "attachment");
            paths[i] = model.mjcf().toAbsolutePath().toString();
            roots[i] = model.rootBody(); prefixes[i] = model.prefix();
        }
        long active = openHandle();
        ModelVersions next = ModelVersions.read(xml, attachments);
        MjcfLayout nextLayout = MjcfLayout.read(xml, attachments);
        try { nRebuild(active, xml, paths, roots, prefixes); }
        finally { bindings.clear(); }
        models = next;
        layout = nextLayout;
        colliders = null;
        layout.crossCheck(this);
    }
    public void step(int substeps) { nStep(openHandle(), substeps); }
    public boolean hasCompiledScene() { return models != null; }
    /** Restore the latest valid integration checkpoint and select PGS/sparse for this world. */
    public void restoreLastGoodWithRobustOptions() { nRecover(openHandle(), true); }
    public void restoreCheckpointForRebuild() { nRecover(openHandle(), false); }
    public void exportCheckpoint(java.nio.file.Path prefix) { nExport(openHandle(), prefix.toAbsolutePath().toString()); }
    /** Warning counters are diagnostics, never fatal. Report each kind once per world. */
    public void reportWarnings(String world) {
        long[] counts = nWarnings(openHandle());
        lastWarnings = counts;
        for (int i = 0; i < counts.length; i++) if (counts[i] > 0 && !reportedWarnings[i] && (i != counts.length - 2 || java.util.Arrays.stream(counts, 0, i).sum() == 0)) {
            reportedWarnings[i] = true;
            dev.mujocraft.MujoCraft.LOGGER.warn("MuJoCo warning world={} kind={} count={}", world, WARNING_NAMES[i], counts[i]);
        }
    }
    public long[] warningCounts() { return nWarnings(openHandle()); }
    void forceErrorForTest(int failedSteps, String message) { nTestError(openHandle(), failedSteps, message); }
    public long collisionFallbacks() { return lastWarnings[lastWarnings.length-1]; }
    void loadFixtureForTest(String prefix) { nLoadFixture(openHandle(), prefix); }
    double[] diagnosticsForTest() { return nDiagnostics(openHandle()); }
    void makeSingularForTest() { nTestSingular(openHandle()); }
    void forceWarningForTest(int kind) { nTestWarning(openHandle(), kind); }
    public double time() { return nScalar(openHandle(), 0, false, 0); }
    public void time(double value) { nScalar(openHandle(), 0, true, value); }
    public double timestep() { return nScalar(openHandle(), 1, false, 0); }
    public void timestep(double value) { nScalar(openHandle(), 1, true, value); }
    /** Flattened qpos widths: free=7, ball=4, hinge/slide=1. */
    public double[] jointPositions(String[] names) { return nBoundValues(openHandle(), binding(0, names), null); }
    public void jointPositions(String[] names, double[] values) { nBoundValues(openHandle(), binding(0, names), Objects.requireNonNull(values)); }
    /** Flattened qvel widths: free=6, ball=3, hinge/slide=1. */
    public double[] jointVelocities(String[] names) { return nBoundValues(openHandle(), binding(1, names), null); }
    public void jointVelocities(String[] names, double[] values) { nBoundValues(openHandle(), binding(1, names), Objects.requireNonNull(values)); }
    public double[] controls(String[] names) { return nBoundValues(openHandle(), binding(2, names), null); }
    public void controls(String[] names, double[] values) { nBoundValues(openHandle(), binding(2, names), Objects.requireNonNull(values)); }
    public double[] sensor(String name) { return nSensor(openHandle(), Objects.requireNonNull(name)); }
    /** Seven values per body: world XYZ, quaternion WXYZ, after current forward kinematics. */
    public double[] bodyPoses(String[] names) { return nBoundValues(openHandle(), binding(3, names), null); }
    /** World linear XYZ followed by world angular XYZ. */
    public double[] bodyVelocity(String name) { return nBodyVelocity(openHandle(), Objects.requireNonNull(name)); }
    /** Named integration state, excluding shared scene time; prefixes must remain stable. */
    public byte[] snapshot(String prefix) {
        byte[] payload = nSnapshot(openHandle(), Objects.requireNonNull(prefix));
        return BackendSnapshot.encode(id(), models.select(prefix), payload);
    }
    public void restore(byte[] snapshot) {
        long active = openHandle(); Objects.requireNonNull(snapshot);
        // Legacy MuJoCo-only saves had the raw MCS1 format and no model tag.
        boolean legacy = snapshot.length >= 4 && snapshot[0] == 'M' && snapshot[1] == 'C' && snapshot[2] == 'S' && snapshot[3] == '1';
        if (models == null) throw new IllegalStateException("MuJoCo world has no compiled scene");
        nRestore(active, legacy ? snapshot : BackendSnapshot.decode(snapshot, id(), models.all()));
    }
    /** Sets persistent world force XYZ then torque XYZ about this body's inertial COM. */
    public void externalWrench(String body, double[] forceTorque) { nExternalWrench(openHandle(), Objects.requireNonNull(body), Objects.requireNonNull(forceTorque)); }
    /** External contact force/torque on the body's subtree, in world axes about its inertial COM. */
    public double[] contactWrench(String body) {
        long start = PhysicsTimings.start();
        try { return nContactWrench(openHandle(), Objects.requireNonNull(body)); }
        finally { PhysicsTimings.finish(PhysicsTimings.CONTACT, start); }
    }
    /** Contact force/torque on first's subtree from second's subtree only, world axes about first's COM. */
    public double[] contactWrenchBetween(String first, String second) {
        long start = PhysicsTimings.start();
        try { return nContactWrenchBetween(openHandle(), Objects.requireNonNull(first), Objects.requireNonNull(second)); }
        finally { PhysicsTimings.finish(PhysicsTimings.CONTACT, start); }
    }
    public double[] state(String bodyName) { return nState(openHandle(), bodyName); }
    public void setState(String bodyName, double[] state) { nSetState(openHandle(), bodyName, state); }
    public void impulse(String bodyName, double x, double y, double z) {
        nImpulse(openHandle(), bodyName, x, y, z);
    }
    /** Impulse (N·s, MuJoCo world axes) applied at a MuJoCo world point on any named body. */
    public void impulseAt(String bodyName, double[] impulse, double[] point) {
        nImpulseAt(openHandle(), Objects.requireNonNull(bodyName), new double[]{impulse[0], impulse[1], impulse[2], point[0], point[1], point[2]});
    }

    @Override public List<ColliderGeometry> collisionGeometry() {
        if (colliders != null) return colliders;
        double[] packed = nCollisionGeometry(openHandle());
        String[] keys = nColliderKeys(openHandle());
        var result = new ArrayList<ColliderGeometry>();
        int offset = 0;
        while (offset < packed.length) {
            int id = (int) packed[offset++], body = (int) packed[offset++], type = (int) packed[offset++];
            double x = packed[offset++], y = packed[offset++], z = packed[offset++];
            int count = (int) packed[offset++];
            float[] vertices = new float[count];
            for (int i = 0; i < count; i++) vertices[i] = (float) packed[offset++];
            result.add(new ColliderGeometry(id, body, type, x, y, z, vertices, keys[result.size()]));
        }
        colliders = List.copyOf(result);
        return colliders;
    }
    @Override public double[] collisionPoses() { return nCollisionPoses(openHandle()); }
    @Override public double collideEntity(int geometry, double[] point, double[] normal, double[] velocity, double mass) {
        return nCollideEntity(openHandle(), geometry,
            new double[]{point[0], point[1], point[2], normal[0], normal[1], normal[2], velocity[0], velocity[1], velocity[2], mass});
    }
    @Override public void colliderImpulse(int geometry, double[] point, double[] impulse) {
        nColliderImpulse(openHandle(), geometry, new double[]{point[0], point[1], point[2], impulse[0], impulse[1], impulse[2]});
    }

    private long openHandle() {
        if (handle == 0) throw new IllegalStateException("MuJoCo world has been closed");
        return handle;
    }

    @Override public void close() {
        if (handle != 0) {
            long closing = handle;
            handle = 0;
            nClose(closing);
        }
    }

    private static native long nCreate();
    private static native String nVersion();
    private static native void nRebuild(long handle, String xml, String[] paths, String[] roots, String[] prefixes);
    private static native void nStep(long handle, int substeps);
    private static native void nRecover(long handle, boolean recompute);
    private static native void nLoadFixture(long handle, String prefix);
    private static native double[] nDiagnostics(long handle);
    private static native void nTestSingular(long handle);
    private static native void nExport(long handle, String prefix);
    private static native long[] nWarnings(long handle);
    private static native void nTestError(long handle, int failedSteps, String message);
    private static native void nTestWarning(long handle, int kind);
    private static native double nScalar(long handle, int kind, boolean set, double value);
    private static native int nBind(long handle, int kind, String[] names);
    private static native double[] nBoundValues(long handle, int binding, double[] values);
    private static native double[] nSensor(long handle, String name);
    private static native double[] nBodyVelocity(long handle, String name);
    private static native byte[] nSnapshot(long handle, String prefix);
    private static native void nRestore(long handle, byte[] snapshot);
    private static native void nExternalWrench(long handle, String body, double[] forceTorque);
    private static native double[] nContactWrench(long handle, String body);
    private static native double[] nContactWrenchBetween(long handle, String first, String second);
    private static native double[] nState(long handle, String name);
    private static native void nSetState(long handle, String name, double[] state);
    private static native void nImpulse(long handle, String name, double x, double y, double z);
    private static native void nImpulseAt(long handle, String name, double[] impulsePoint);
    private static native double[] nCollisionGeometry(long handle);
    private static native String[] nColliderKeys(long handle);
    private static native double[] nCollisionPoses(long handle);
    private static native double nCollideEntity(long handle, int geometry, double[] contact);
    private static native void nColliderImpulse(long handle, int geometry, double[] pointImpulse);
    private static native void nClose(long handle);
}
