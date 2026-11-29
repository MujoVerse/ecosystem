package dev.mujocraft.physics;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class GeometryTest {
    @Test void basisIsRightHandedAndRoundTrips() {
        assertArrayEquals(new double[] {0, 0, 1}, Frames.toMujoco(0, 1, 0), 1e-12);
        assertArrayEquals(new double[] {0, -1, 0}, Frames.toMujoco(0, 0, 1), 1e-12);
        double[] mj = Frames.toMujoco(2, 3, 5);
        assertArrayEquals(new double[] {2, 3, 5}, Frames.toMinecraft(mj[0], mj[1], mj[2]), 1e-12);
        double[] q = Frames.quaternionToMujoco(.5, .5, .5, .5);
        assertArrayEquals(new double[] {.5, .5, .5, .5}, Frames.quaternionToMinecraft(q[0], q[1], q[2], q[3]), 1e-12);
    }

    @Test void mergingPreservesMissingVoxelAndSlabHeight() {
        var result = BoxMerger.merge(List.of(
            new CollisionBox(0, 0, 0, 1, .5, 1), new CollisionBox(1, 0, 0, 2, .5, 1),
            new CollisionBox(0, 0, 1, 1, .5, 2)));
        assertEquals(2, result.size());
        double volume = result.stream().mapToDouble(b -> (b.maxX() - b.minX()) * (b.maxY() - b.minY()) * (b.maxZ() - b.minZ())).sum();
        assertEquals(1.5, volume);
        assertTrue(result.stream().allMatch(b -> b.maxY() == .5));
        assertTrue(result.stream().noneMatch(b -> b.minX() < 1.5 && b.maxX() > 1.5 && b.minZ() < 1.5 && b.maxZ() > 1.5));
    }
}
