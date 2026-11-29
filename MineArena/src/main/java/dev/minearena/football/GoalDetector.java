package dev.minearena.football;

import net.minecraft.util.math.Vec3d;

/** Continuous positive-X crossing of a whole ball through the actual block-built goal opening. */
public final class GoalDetector {
    /** MuJoCo's soft resting contact penetrates the floor by about .4 mm in the reference fixture. */
    public static final double FLOOR_CONTACT_TOLERANCE = .002;
    public record Crossing(double fraction, Vec3d center, double clearedPlaneX) {}
    private GoalDetector() {}

    public static Crossing crossing(Vec3d previous, Vec3d current, double goalLineX, double lineWidth,
                                    double goalCenterZ, double floorY, double goalWidth, double goalHeight,
                                    double radius) {
        double plane = goalLineX + lineWidth / 2 + radius;
        if (!(previous.x < plane && current.x >= plane && current.x > previous.x)) return null;
        double fraction = (plane - previous.x) / (current.x - previous.x);
        Vec3d crossing = previous.lerp(current,fraction);
        if (Math.abs(crossing.z - goalCenterZ) + radius > goalWidth / 2) return null;
        if (crossing.y + radius > floorY + goalHeight) return null;
        if (crossing.y - radius < floorY - FLOOR_CONTACT_TOLERANCE) return null;
        return new Crossing(fraction,crossing,plane);
    }
}
