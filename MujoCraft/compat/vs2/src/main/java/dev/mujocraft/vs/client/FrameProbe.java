package dev.mujocraft.vs.client;

import com.google.gson.JsonObject;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.util.math.AffineTransformation;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4dc;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.valkyrienskies.core.api.ships.ClientShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Per rendered frame, reconstructs where the client actually draws one MuJoCo body's centre (lerped entity
 * position + interpolated display transformation) and expresses it in the VS ship frame using VS's own
 * per-frame render transform. A body resting on a rotating deck should then be still in ship coordinates;
 * any frame-to-frame motion there is visible jitter of the block against the ship.
 */
final class FrameProbe {
    private final UUID display;
    private final long ship;
    private final double half;
    private final List<double[]> samples = new ArrayList<>(); // t(s), world xyz, ship-local xyz
    private DisplayEntity.BlockDisplayEntity entity;

    FrameProbe(UUID display, long ship, double half) { this.display = display; this.ship = ship; this.half = half; }

    void frame(MinecraftClient client, float tickDelta) {
        if (client.world == null) return;
        if (entity == null || entity.isRemoved()) {
            entity = null;
            for (Entity candidate : client.world.getEntities()) {
                if (candidate.getUuid().equals(display) && candidate instanceof DisplayEntity.BlockDisplayEntity d) entity = d;
            }
            if (entity == null) return;
        }
        ClientShip vsShip = VSGameUtilsKt.getShipObjectWorld(client.world).getLoadedShips().getById(ship);
        DisplayEntity.RenderState state = entity.getRenderState();
        if (vsShip == null || state == null) return;
        AffineTransformation t = state.transformation().interpolate(entity.getLerpProgress(tickDelta));
        Vector3f corner = t.getTranslation();
        Quaternionf rotation = t.getLeftRotation();
        Vector3f toCenter = rotation.transform(new Vector3f((float) half, (float) half, (float) half));
        Vec3d base = entity.getLerpedPos(tickDelta);
        Vector3d world = new Vector3d(base.x + corner.x + toCenter.x, base.y + corner.y + toCenter.y, base.z + corner.z + toCenter.z);
        Matrix4dc worldToShip = vsShip.getRenderTransform().getWorldToShip();
        Vector3d local = worldToShip.transformPosition(new Vector3d(world));
        samples.add(new double[] {System.nanoTime() * 1e-9, world.x, world.y, world.z, local.x, local.y, local.z});
    }

    /** Summary statistics; see class comment. */
    JsonObject summary() {
        JsonObject out = new JsonObject();
        int n = samples.size();
        out.addProperty("frames", n);
        if (n < 10) return out;
        double duration = samples.get(n - 1)[0] - samples.get(0)[0];
        out.addProperty("seconds", duration);
        out.addProperty("meanFps", (n - 1) / duration);
        double[] localStep = new double[n - 1], worldStep = new double[n - 1];
        for (int i = 1; i < n; i++) {
            localStep[i - 1] = distance(samples.get(i), samples.get(i - 1), 4);
            worldStep[i - 1] = distance(samples.get(i), samples.get(i - 1), 1);
        }
        out.addProperty("shipFrameStepRmsMetres", rms(localStep));
        out.addProperty("shipFrameStepMaxMetres", Arrays.stream(localStep).max().orElse(0));
        double median = median(worldStep);
        out.addProperty("worldStepMedianMetres", median);
        // Snap signature: frames where the body does not move although it moves on average (position held
        // between 20 Hz updates), and the spread of per-frame steps relative to the mean step.
        double mean = Arrays.stream(worldStep).average().orElse(0);
        long stalled = Arrays.stream(worldStep).filter(step -> step < 0.1 * mean).count();
        out.addProperty("worldStepMeanMetres", mean);
        out.addProperty("worldStalledFrameFraction", mean > 1e-4 ? (double) stalled / worldStep.length : 0);
        out.addProperty("worldStepCoefficientOfVariation", mean > 0 ? std(worldStep, mean) / mean : 0);
        return out;
    }

    private static double distance(double[] a, double[] b, int offset) {
        double dx = a[offset] - b[offset], dy = a[offset + 1] - b[offset + 1], dz = a[offset + 2] - b[offset + 2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
    private static double rms(double[] values) {
        double sum = 0;
        for (double v : values) sum += v * v;
        return Math.sqrt(sum / values.length);
    }
    private static double std(double[] values, double mean) {
        double sum = 0;
        for (double v : values) sum += (v - mean) * (v - mean);
        return Math.sqrt(sum / values.length);
    }
    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }
}
