package dev.minepilot.control;

import dev.mujobots.api.PhysicalRobot;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Shared player/agent admission for the existing flat-ground CHASE task. Server thread only. */
public final class GroundTarget {
    private GroundTarget() {}
    public static boolean valid(Entity body, Vec3d point) {
        double feet = body instanceof PhysicalRobot p ? body.getY()-p.standingHeight() : body.getY();
        if (!Double.isFinite(point.x)||!Double.isFinite(point.y)||!Double.isFinite(point.z)
            ||point.squaredDistanceTo(body.getPos())>48*48||Math.abs(point.y-feet)>.3) return false;
        ServerWorld world=(ServerWorld)body.getWorld();
        BlockPos support=BlockPos.ofFloored(point.add(0,-.02,0));
        if (!world.isChunkLoaded(support)) return false;
        double x=point.x-support.getX(), z=point.z-support.getZ();
        for (var box:world.getBlockState(support).getCollisionShape(world,support).getBoundingBoxes())
            if(x>=box.minX-.001&&x<=box.maxX+.001&&z>=box.minZ-.001&&z<=box.maxZ+.001
                &&Math.abs(point.y-support.getY()-box.maxY)<.06) return true;
        return false;
    }
}
