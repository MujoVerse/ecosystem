package dev.mujocraft.physics;

final class FakeConformanceTest extends BackendConformance {
    @Override protected PhysicsBackend create() { return new FakeBackend(); }
}
