package dev.mujobots.api;

import net.minecraft.nbt.NbtCompound;

/**
 * Per-entity ball interaction supplied by a mod. Joint arrays use the robot's
 * model joint order, radians and seconds; implementations own their dimensions
 * and control timing. Returned arrays are snapshots, not mutable controller state.
 */
public interface BallSkill {
    /** Legacy providers implement SHOOT only; selecting an unsupported mode must not mutate state. */
    default boolean select(FootballAction action) { return action == FootballAction.SHOOT; }
    /** Reject unsupported request options before changing the current skill or controller state. */
    default boolean accepts(FootballRequest request) { return true; }
    /** Finite providers finish once; repeated lease renewals must not restart the action. */
    default boolean finished() { return false; }
    /** Remaining physics substeps until the next control update, and live targets. */
    record Handoff(int countdown, double[] targets) {
        public Handoff { targets = targets.clone(); }
        @Override public double[] targets() { return targets.clone(); }
    }

    void begin(Handoff state);

    /**
     * Planar ball position (forward/left metres), visibility, robot-relative
     * target heading (radians), speed (m/s), and foot (0 auto, 1 left, 2 right).
     */
    void command(double ballForward, double ballLeft, boolean visible,
                 double targetHeading, double speed, int preferredFoot);

    /** Optional physical context in torso-yaw axes, in metres and m/s.
     * Velocity is the ball's world velocity, rotated into those axes. Sole XY
     * is the midpoint of the soles relative to the root used by command().
     * Existing providers retain their command contract through this no-op.
     */
    default void ballKinematics(double velocityForward,double velocityLeft,double soleForward,double soleLeft) {}

    /** Joint torque in Nm; orientation is body-to-world WXYZ, gyro is body-local rad/s. */
    double[] substep(double[] q, double[] dq, double[] orientation, double[] gyro);
    double[] targets();
    /** Last policy action in model joint order; zero for joints without a policy output. */
    double[] lastAction();
    int countdown();
    long policySteps();
    /** Telemetry label owned by the provider. */
    String modeLabel();
    /** Release control without discarding the targets/timing needed for handoff. */
    void stop();
    /** Opaque provider state; the entity stores it without interpreting its layout. */
    NbtCompound save();
    void restore(NbtCompound state);
}
