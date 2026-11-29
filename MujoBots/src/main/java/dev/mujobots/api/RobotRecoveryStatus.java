package dev.mujobots.api;

/** Physical recovery state owned by the robot, independent of player/task controls. */
public record RobotRecoveryStatus(State state, boolean available, boolean ownsBody, String variant,
                                  long policySteps, String message) {
    public enum State { READY, FALLING, FALLEN, PREPARING, RECOVERING, VERIFYING, FAILED }
}
