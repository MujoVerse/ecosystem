package dev.mujocraft.world;

import dev.mujocraft.physics.BoxMerger;
import dev.mujocraft.physics.CollisionBox;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

final class TerrainCollector {
    // Local loaded terrain only. This is a capture margin, not a movement fence.
    private static final double MARGIN = 6;
    private final LongOpenHashSet visited = new LongOpenHashSet();
    private java.util.List<Box> cachedBounds;
    private Vec3d cachedAnchor;
    private java.util.List<CollisionBox> cached;
    void invalidate() { cached = null; }
    void invalidate(BlockPos position) {
        if (cached == null || cachedBounds == null) return;
        // A one-block halo also covers neighbor-dependent vanilla shapes.
        for (Box bounds : cachedBounds) if (bounds.expand(MARGIN + 1).intersects(new Box(position))) {
            invalidate(); return;
        }
    }
    TerrainCollector() {}

    java.util.List<CollisionBox> collect(ServerWorld world, Collection<Box> bounds, Vec3d anchor) {
        java.util.List<Box> current = java.util.List.copyOf(bounds);
        if (cached != null && current.equals(cachedBounds) && anchor.equals(cachedAnchor)) return cached;
        // Mutations/chunk events invalidate stable geometry. Animated block-entity
        // collision shapes require resampling even without a block-state change.
        visited.clear();
        boolean cacheable = true;
        Set<CollisionBox> boxes = new HashSet<>();
        int loadedX = Integer.MIN_VALUE, loadedZ = Integer.MIN_VALUE;
        boolean loaded = false;
        for (Box bound : bounds) {
            Box area = bound.expand(MARGIN);
            BlockPos min = BlockPos.ofFloored(area.minX, Math.max(area.minY, world.getBottomY()), area.minZ);
            BlockPos max = BlockPos.ofFloored(area.maxX, Math.min(area.maxY, world.getTopY() - 1), area.maxZ);
            for (BlockPos pos : BlockPos.iterate(min, max)) {
                if (!visited.add(pos.asLong())) continue;
                int chunkX = pos.getX() >> 4, chunkZ = pos.getZ() >> 4;
                if (chunkX != loadedX || chunkZ != loadedZ) {
                    loadedX = chunkX; loadedZ = chunkZ;
                    loaded = world.isChunkLoaded(pos);
                }
                if (!loaded) continue;
                var state = world.getBlockState(pos);
                if (state.isAir()) continue;
                if (state.hasBlockEntity() || state.getBlock().hasDynamicBounds()) cacheable = false;
                for (Box b : state.getCollisionShape(world, pos).getBoundingBoxes()) {
                    boxes.add(new CollisionBox(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ)
                        .offset(pos.getX() - anchor.x, pos.getY() - anchor.y, pos.getZ() - anchor.z));
                }
            }
        }
        cachedBounds = current; cachedAnchor = anchor;
        var result = BoxMerger.merge(new ArrayList<>(boxes));
        cached = cacheable ? result : null;
        return result;
    }
}
