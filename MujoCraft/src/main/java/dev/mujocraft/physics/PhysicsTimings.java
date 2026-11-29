package dev.mujocraft.physics;

/** Optional owner-thread phase counters for JFR showcase runs; no physics state. */
public final class PhysicsTimings {
    public static final int CONTACT = 0, INFERENCE = 1, OBSERVATION = 2;
    private static final boolean ENABLED = Boolean.getBoolean("mujocraft.profileTicks");
    private static final ThreadLocal<long[]> COUNTERS = ThreadLocal.withInitial(() -> new long[3]);
    private PhysicsTimings() {}
    public static long start() { return ENABLED ? System.nanoTime() : 0; }
    public static void finish(int kind, long start) { if (start != 0) COUNTERS.get()[kind] += System.nanoTime() - start; }
    public static void reset() { if (ENABLED) java.util.Arrays.fill(COUNTERS.get(), 0); }
    public static long[] snapshot() { return ENABLED ? COUNTERS.get().clone() : new long[3]; }
}
