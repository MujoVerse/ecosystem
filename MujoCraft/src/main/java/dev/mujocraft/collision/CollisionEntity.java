package dev.mujocraft.collision;

import net.minecraft.util.math.Vec3d;

public interface CollisionEntity {
    EntityContact mujocraft$contact();
    Vec3d mujocraft$vanillaMovement(Vec3d movement);
}
