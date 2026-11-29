package dev.mujocraft.vs;

import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.api.ships.ShipPhysicsListener;
import org.valkyrienskies.core.api.world.PhysLevel;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Transient (never saved) per-ship queue of hammer impulses, drained in the next VS physics frame. */
public final class ShipImpulseAttachment implements ShipPhysicsListener {
    private record Hit(Vector3d impulse, Vector3d worldPoint) {}
    private final Queue<Hit> pending = new ConcurrentLinkedQueue<>();
    /** Total impulse applied so far (N·s, world axes), for diagnostics. */
    public volatile double[] appliedImpulse = new double[3];

    void add(Vector3d impulse, Vector3d worldPoint) {
        if (impulse.isFinite() && worldPoint.isFinite()) pending.add(new Hit(impulse, worldPoint));
    }

    @Override public void physTick(PhysShip ship, PhysLevel level) {
        throw new IllegalStateException("MuJoCraft requires the VS2 delta-bearing physics callback");
    }

    @Override public void physTick(PhysShip ship, PhysLevel level, double delta) {
        if (!(delta > 0)) return;
        for (Hit hit; (hit = pending.poll()) != null; ) {
            // Average force over this frame whose time integral is exactly the requested impulse.
            ship.applyWorldForce(new Vector3d(hit.impulse()).div(delta), hit.worldPoint());
            double[] total = appliedImpulse;
            appliedImpulse = new double[] {total[0] + hit.impulse().x, total[1] + hit.impulse().y, total[2] + hit.impulse().z};
        }
    }
}
