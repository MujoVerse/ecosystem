package dev.mujobots.api;
/** Robot-side ownership API. Implementations never accept external root transforms. */
public interface ControllableRobot {
    RobotCapabilities capabilities();
    default FootballCapabilities footballCapabilities() { return FootballCapabilities.shooting(capabilities()); }
    default boolean requestFootball(FootballRequest request) { return false; }
    RobotControlSource controlSource();
    boolean claimControl(RobotControlSource source);
    void releaseControl(String reason);
    RobotObservation observation();
    RobotRecoveryStatus recoveryStatus();
    /** Request a real controller-driven get-up; returns false unless recovery is currently available. */
    boolean requestRecovery();
}
