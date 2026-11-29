package dev.mujocraft.physics;

final class MujocoConformanceTest extends BackendConformance {
    @Override protected PhysicsBackend create() { return PhysicsBackends.create(PhysicsBackends.MUJOCO); }
}
