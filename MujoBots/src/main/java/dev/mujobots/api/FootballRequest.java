package dev.mujobots.api;

import java.util.Objects;
import java.util.UUID;

/** World heading in radians, target ball speed in m/s, foot 0=auto/1=left/2=right. */
public record FootballRequest(FootballAction action, UUID ball, double worldHeading, double speed, int preferredFoot) {
    public FootballRequest {
        Objects.requireNonNull(action); Objects.requireNonNull(ball);
        if (!Double.isFinite(worldHeading) || !Double.isFinite(speed) || speed < 0 || preferredFoot < 0 || preferredFoot > 2)
            throw new IllegalArgumentException("Invalid football request");
    }
}
