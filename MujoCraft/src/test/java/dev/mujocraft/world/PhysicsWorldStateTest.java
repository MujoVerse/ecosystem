package dev.mujocraft.world;

import dev.mujocraft.physics.PhysicsBackends;
import net.minecraft.nbt.NbtCompound;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PhysicsWorldStateTest {
    @Test void legacyWorldWithoutBackendIdLoadsAsMujocoAndPersistsSelection() {
        NbtCompound legacy = new NbtCompound();legacy.putLong("substeps",123);legacy.putDouble("simulationTime",.246);
        PhysicsWorldState loaded = PhysicsWorldState.read(legacy,null);
        assertEquals("mujoco",loaded.backendId);assertEquals(123,loaded.substeps);assertEquals(.246,loaded.simulationTime);
        NbtCompound saved = loaded.writeNbt(new NbtCompound(),null);
        assertEquals("mujoco",saved.getString("backendId"));assertEquals("mujoco",PhysicsWorldState.read(saved,null).backendId);
    }
    @Test void unknownSavedBackendIsRetainedAndFailsWithoutFallback() {
        NbtCompound saved = new NbtCompound();saved.putString("backendId","missing-engine");
        var state=PhysicsWorldState.read(saved,null);
        assertEquals("missing-engine",state.backendId);
        assertThrows(IllegalArgumentException.class,()->PhysicsBackends.create(state.backendId));
    }
}
