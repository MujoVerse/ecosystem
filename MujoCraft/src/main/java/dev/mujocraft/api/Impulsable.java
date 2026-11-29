package dev.mujocraft.api;

import net.minecraft.util.math.Vec3d;

/**
 * An entity backed by MuJoCo bodies that accepts an instantaneous impulse, e.g. from the
 * physics hammer. Server thread only.
 */
public interface Impulsable {
    /** Mass (kg) used to scale tools so a hit means a similar velocity change for any target. */
    double impulseMass();

    /**
     * @param impulse    N·s in Minecraft world axes
     * @param worldPoint Minecraft world position of the hit; off-centre hits also add spin
     */
    void applyImpulse(Vec3d impulse, Vec3d worldPoint);
}
