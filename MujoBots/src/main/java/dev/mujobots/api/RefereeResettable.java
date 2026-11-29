package dev.mujobots.api;

import net.minecraft.util.math.Vec3d;

/**
 * Optional explicit referee placement. The body is placed standing at {@code feet} with Minecraft
 * yaw {@code yaw} at the next native step boundary and its controllers restart. Server only.
 * Never used by get-up recovery.
 */
public interface RefereeResettable {
    void refereeReset(Vec3d feet,float yaw);
}
