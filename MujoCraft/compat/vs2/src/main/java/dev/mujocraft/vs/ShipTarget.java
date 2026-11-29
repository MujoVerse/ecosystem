package dev.mujocraft.vs;

import dev.mujocraft.api.Impulsable;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.LoadedServerShip;

/**
 * A whole VS ship as a hammer target. VS2 2.4.11 exposes no impulse call; its public physics-thread API
 * is {@code PhysShip.applyWorldForce(force, worldPos)}. The impulse J is therefore applied as the force
 * J / delta for exactly one VS physics frame, at the hit point (which also adds the matching torque).
 */
public record ShipTarget(LoadedServerShip ship) implements Impulsable {
    @Override public double impulseMass() { return ship.getInertiaData().getMass(); }

    @Override public void applyImpulse(Vec3d impulse, Vec3d worldPoint) {
        ShipImpulseAttachment queue = ship.getAttachment(ShipImpulseAttachment.class);
        if (queue == null) {
            queue = new ShipImpulseAttachment();
            ship.setAttachment(queue);
        }
        queue.add(new Vector3d(impulse.x, impulse.y, impulse.z), new Vector3d(worldPoint.x, worldPoint.y, worldPoint.z));
    }
}
