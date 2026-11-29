package dev.mujobots.api;

import dev.mujobots.entity.RobotEntity;
import dev.mujocraft.api.Impulsable;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * One server-owned controller per live robot. Kinds own observation construction,
 * inference cadence, PD gains, handoffs and opaque saved state, not entity types.
 * A plain observation -> policy -> PD implementation uses the same native callbacks.
 */
public interface RobotController extends ControllableRobot, PhysicalRobot, Impulsable {
    RobotEntity entity();
    void spawnAt(Vec3d feet, float yaw);
    Box physicsBounds();
    void walk(double forward, double left, double turn);
    void save(NbtCompound state);
    void restore(NbtCompound state);
    void acceptPoses(NbtCompound poses);
    double[] rootState();
    byte[] nativeSnapshot();
    default double dismountOffset() { return 1.2; }
    default BallSkill ballSkill() { return null; }
    default void startBallSkill() {}
    default void stopBallSkill() {}
    default LocomotionHandoff handoff() { return null; }
    default RobotAppearance appearance() { return null; }
    default RefereeResettable referee() { return null; }
    default RobotDribble dribble() { return null; }
}
