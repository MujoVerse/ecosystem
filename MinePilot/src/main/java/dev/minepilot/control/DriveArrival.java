package dev.minepilot.control;

/** Flat-ground setpoint control over measured native state, never over entity transforms. */
public final class DriveArrival {
    public static final double POSITION_TOLERANCE = .25, SPEED_TOLERANCE = .18;
    public static final double HEADING_TOLERANCE = .12, YAW_RATE_TOLERANCE = .20, STABLE_SECONDS = .6;
    public record Step(DriveMath.Command command, String phase, double distance, double headingError,
                       double stableSeconds, boolean stalled, boolean completed, boolean expired) {}
    private double stableSince = Double.NaN, started = Double.NaN, progressAt, bestDistance = Double.POSITIVE_INFINITY;
    private final boolean precise;

    /** Legacy callers keep their original physical-settling contract. */
    public DriveArrival() { this(true); }
    public DriveArrival(boolean precise) { this.precise = precise; }

    public Step update(double dx, double dz, double yaw, double vx, double vy, double yawRate,
                       double time, double speed, Double heading) {
        double distance = Math.hypot(dx, dz), actualSpeed = Math.hypot(vx, vy);
        double error = heading == null ? 0 : DriveMath.wrap(heading - yaw);
        if (Double.isNaN(started)) { started = time; progressAt = time; }
        if (distance < bestDistance - .08) { bestDistance = distance; progressAt = time; }
        boolean inPosition = distance <= POSITION_TOLERANCE;
        boolean aligned = heading == null || Math.abs(error) <= HEADING_TOLERANCE;
        boolean stable = inPosition && aligned && actualSpeed <= SPEED_TOLERANCE
            && Math.abs(yawRate) <= YAW_RATE_TOLERANCE;
        if (!stable) stableSince = Double.NaN;
        else if (Double.isNaN(stableSince)) stableSince = time;
        double stableSeconds = Double.isNaN(stableSince) ? 0 : Math.max(0, time - stableSince);
        boolean completed = precise ? stableSeconds >= STABLE_SECONDS : inPosition && aligned;
        String phase = completed ? precise ? "completed" : "reached" : inPosition ? !aligned ? "aligning" : stable ? "settling" : "braking"
            : distance < 1.2 ? "braking" : "approaching";
        DriveMath.Command command;
        if (completed) command = new DriveMath.Command(0, 0, 0);
        else if (distance >= 1.2) {
            command = DriveMath.chase(dx, dz, yaw, Math.min(speed, Math.sqrt(1.1 * Math.max(0, distance - .18))));
        } else {
            double localX = Math.cos(yaw) * dx - Math.sin(yaw) * dz;
            double localY = -Math.sin(yaw) * dx - Math.cos(yaw) * dz;
            // Ordinary reach retains motion for handoff; precise goals use stronger measured-velocity damping.
            double gain = precise ? .9 : 1.8, damping = precise ? .45 : .2;
            double x = (distance < .14 ? 0 : localX * gain) - vx * damping;
            double y = (distance < .14 ? 0 : localY * gain) - vy * damping;
            double limit = Math.min(speed, precise ? .65 : 1), scale = Math.min(1, limit / Math.max(1e-9, Math.hypot(x, y)));
            double turn = heading == null ? 0 : DriveMath.clamp(error * 1.8 - yawRate * .25, -.8, .8);
            if (heading != null && aligned && Math.abs(yawRate) < YAW_RATE_TOLERANCE) turn = 0;
            command = new DriveMath.Command(x * scale, y * scale, turn);
        }
        return new Step(command, phase, distance, error, stableSeconds,
            !inPosition && time - progressAt >= 5, completed, !completed && time - started >= 60);
    }
}
