package dev.mujocraft.world;

import net.minecraft.util.math.Box;
import java.util.Collection;

/** Stable, bounded capture coverage; motion inside it does not resize terrain geoms. */
final class TerrainCaptureWindow {
    private TerrainCaptureWindow() {}

    static Box around(Box bounds) { return bounds.expand(12,1,12); }

    static boolean covers(Box window,Box bounds) {
        return bounds.minX>=window.minX&&bounds.maxX<=window.maxX
            &&bounds.minY>=window.minY&&bounds.maxY<=window.maxY
            &&bounds.minZ>=window.minZ&&bounds.maxZ<=window.maxZ;
    }

    /** Existing windows are shared terrain coverage, irrespective of actor ownership. */
    static boolean coversAll(Collection<Box> windows,Collection<Box> bodies) {
        return bodies.stream().allMatch(body -> windows.stream().anyMatch(window -> covers(window,body)));
    }
}
