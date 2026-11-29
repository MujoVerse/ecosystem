package dev.mujocraft.physics;

/** Explicit runtime selection. FakeBackend exists only in test sources. */
public final class PhysicsBackends {
    public static final String MUJOCO = "mujoco";
    private PhysicsBackends() {}
    public static PhysicsBackend create(String id) {
        if (MUJOCO.equals(id)) return new NativePhysicsWorld();
        throw new IllegalArgumentException("Unknown or unavailable physics backend '" + id + "'; installed: mujoco");
    }
    public static String version(String id) {
        try (PhysicsBackend backend = create(id)) { return backend.engineVersion(); }
    }
}
