package dev.mujobots.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

import java.util.List;

/**
 * Keyframed camera path evaluated in world time (ticks + partial tick), so it stays in
 * step with physics, exhibit clips and `/tick rate` slow motion. Centripetal-free
 * uniform Catmull-Rom through positions and look-at targets.
 */
public final class CinematicCamera {
    public record Key(double seconds, Vec3d position, Vec3d target) {}
    public record Pose(Vec3d position, float yaw, float pitch) {}

    /**
     * Follow mode: the camera sits at {@code offset} from a tracked point (e.g. the ball)
     * and looks at it. The point is smoothed once per world tick (time constant {@code lag}
     * seconds) and interpolated by tickDelta, so it is frame-rate independent.
     */
    public record Follow(java.util.function.Supplier<Vec3d> source, Vec3d offset, Vec3d aim, double lag, double seconds) {}

    private static List<Key> keys;
    private static Follow follow;
    private static Vec3d previous, current;
    private static long lastTick;
    private static double startTicks;

    private CinematicCamera() {}

    public static void start(List<Key> path) {
        MinecraftClient client = MinecraftClient.getInstance();
        keys = List.copyOf(path);
        startTicks = client.world == null ? 0 : client.world.getTime() + client.getRenderTickCounter().getTickDelta(true);
    }

    public static void startFollow(Follow spec) {
        MinecraftClient client = MinecraftClient.getInstance();
        keys = null;
        follow = spec;
        previous = current = spec.source().get();
        lastTick = client.world == null ? 0 : client.world.getTime();
        startTicks = client.world == null ? 0 : client.world.getTime() + client.getRenderTickCounter().getTickDelta(true);
    }

    /** Advance the smoothed follow point once per world tick; call every client tick. */
    public static void tickFollow() {
        MinecraftClient client = MinecraftClient.getInstance();
        Follow spec = follow;
        if (spec == null || client.world == null) return;
        long now = client.world.getTime();
        if (now == lastTick) return;
        lastTick = now;
        Vec3d point = spec.source().get();
        if (point == null) return;              // keep the last view if the entity is briefly untracked
        if (current == null) current = point;
        previous = current;
        double alpha = spec.lag() <= 0 ? 1 : 1 - Math.exp(-0.05 / spec.lag());
        current = current.add(point.subtract(current).multiply(alpha));
    }

    public static void stop() { keys = null; follow = null; }

    public static boolean active() { return keys != null || follow != null; }

    /** Seconds of world time since the path started. */
    public static double elapsed(float tickDelta) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) return 0;
        return (client.world.getTime() + tickDelta - startTicks) / 20.0;
    }

    public static double duration() {
        if (follow != null) return follow.seconds();
        return keys == null ? 0 : keys.getLast().seconds();
    }

    public static Pose pose(float tickDelta) {
        Follow spec = follow;
        if (spec != null && current != null) {
            Vec3d target = (previous == null ? current : previous.lerp(current, tickDelta)).add(spec.aim());
            return aim(target.add(spec.offset()), target);
        }
        List<Key> path = keys;
        if (path == null || path.isEmpty()) return null;
        double t = Math.clamp(elapsed(tickDelta), 0, path.getLast().seconds());
        int i = 0;
        while (i < path.size() - 2 && path.get(i + 1).seconds() < t) i++;
        Key a = path.get(Math.max(0, i - 1)), b = path.get(i), c = path.get(Math.min(path.size() - 1, i + 1)),
            d = path.get(Math.min(path.size() - 1, i + 2));
        double span = c.seconds() - b.seconds();
        double u = span <= 0 ? 0 : (t - b.seconds()) / span;
        u = u * u * (3 - 2 * u) * .35 + u * .65;   // gentle ease in/out per segment
        Vec3d position = spline(a.position(), b.position(), c.position(), d.position(), u);
        Vec3d target = spline(a.target(), b.target(), c.target(), d.target(), u);
        return aim(position, target);
    }

    private static Pose aim(Vec3d position, Vec3d target) {
        Vec3d look = target.subtract(position);
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(look.y, Math.hypot(look.x, look.z)));
        return new Pose(position, yaw, pitch);
    }

    private static Vec3d spline(Vec3d p0, Vec3d p1, Vec3d p2, Vec3d p3, double u) {
        double u2 = u * u, u3 = u2 * u;
        return p0.multiply(-.5 * u3 + u2 - .5 * u)
            .add(p1.multiply(1.5 * u3 - 2.5 * u2 + 1))
            .add(p2.multiply(-1.5 * u3 + 2 * u2 + .5 * u))
            .add(p3.multiply(.5 * u3 - .5 * u2));
    }
}
