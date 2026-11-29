package dev.mujocraft.collision;

import net.minecraft.util.math.Vec3d;

/** Transient state only: never persisted across teleport, removal, or scene replacement. */
public final class EntityContact {
    public CollisionSpace.Contact support;
    public Vec3d platformVelocity = Vec3d.ZERO;
    public boolean jumping;
    public long lastIntentTick = Long.MIN_VALUE;
    public void clear() { support = null; platformVelocity = Vec3d.ZERO; jumping = false; }
}
