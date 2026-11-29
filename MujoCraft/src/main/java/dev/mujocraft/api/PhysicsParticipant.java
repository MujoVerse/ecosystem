package dev.mujocraft.api;

import dev.mujocraft.physics.PhysicsBackend;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;

/**
 * An articulated object in its server world's shared MuJoCo scene.
 * All callbacks run on the owning Minecraft server thread. Native coordinates
 * use MuJoCo's Z-up basis relative to {@code anchor}; bounds use Minecraft world
 * coordinates. Models and prefixes remain stable for the participant's lifetime.
 */
public interface PhysicsParticipant {
    UUID physicsId();
    RobotModel model();
    Box physicsBounds();

    /** Set initial joint state or restore a saved snapshot. Called once per registration. */
    void initialize(PhysicsBackend physics, Vec3d anchor);

    /** Rebind model-dependent caches, without resetting surviving state or controller history. */
    default void afterRebuild(PhysicsBackend physics, Vec3d anchor) {}

    /** Called immediately before each 2 ms physics step, including across game-tick boundaries. */
    void beforeStep(PhysicsBackend physics, long substep);

    /** Publish render/position state and capture persistence after a completed game tick. */
    void afterTick(PhysicsBackend physics, Vec3d anchor);
}
