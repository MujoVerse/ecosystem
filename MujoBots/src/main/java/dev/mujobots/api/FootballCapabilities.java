package dev.mujobots.api;

import java.util.Map;

/** Only executable provider contracts belong here, never unadapted model catalogs. */
public record FootballCapabilities(Map<FootballAction, Speed> actions) {
    public record Speed(double minimum, double maximum) {
        public Speed {
            if (!Double.isFinite(minimum) || !Double.isFinite(maximum) || minimum < 0 || maximum < minimum)
                throw new IllegalArgumentException("Invalid football speed envelope");
        }
        public double clamp(double value) { return Math.clamp(value, minimum, maximum); }
    }
    public static final FootballCapabilities NONE = new FootballCapabilities(Map.of());
    public FootballCapabilities { actions = Map.copyOf(actions); }
    public boolean supports(FootballAction action) { return actions.containsKey(action); }
    public static FootballCapabilities shooting(RobotCapabilities capabilities) {
        return capabilities.shooting() ? new FootballCapabilities(Map.of(FootballAction.SHOOT,
            new Speed(capabilities.minimumShotSpeed(), capabilities.maximumShotSpeed()))) : NONE;
    }
}
