package dev.mujocraft.vs;

import dev.mujocraft.api.Impulsable;
import net.minecraft.util.math.Vec3d;

/** A MuJoCo body in a VS ship's contact scene, as a hammer target. The impulse is applied on the VS physics thread. */
public record BodyTarget(VsContactAttachment attachment, int index) implements Impulsable {
    @Override public double impulseMass() { return attachment.body(index).mass; }

    @Override public void applyImpulse(Vec3d impulse, Vec3d worldPoint) {
        attachment.queueImpulse(index, new double[] {impulse.x, impulse.y, impulse.z},
            new double[] {worldPoint.x, worldPoint.y, worldPoint.z});
    }
}
