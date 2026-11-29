package dev.mujocraft.api;

import dev.mujocraft.physics.PhysicsBackend;
import net.minecraft.server.world.ServerWorld;

/**
 * One shared-scene integration boundary on the owning server thread, after all
 * PhysicsParticipant.beforeStep controls have been applied and before integration.
 * stepIndex is the persistent scene step about to run; simulationTime is its start
 * time in seconds. Called once per native step (currently 2 ms), across rebuilds.
 * The backend belongs to PhysicsWorld: never close it or retain it for another thread.
 */
@FunctionalInterface
public interface PhysicsStepListener {
    void beforeStep(ServerWorld world, PhysicsBackend backend, long stepIndex, double simulationTime);
}
