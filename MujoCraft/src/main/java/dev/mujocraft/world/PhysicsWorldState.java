package dev.mujocraft.world;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.PersistentState;
import dev.mujocraft.physics.PhysicsBackends;

/** Shared clock and anchor; each participant separately owns its native/controller snapshot. */
final class PhysicsWorldState extends PersistentState {
    static final Type<PhysicsWorldState> TYPE = new Type<>(PhysicsWorldState::new,
        PhysicsWorldState::read, null);
    Vec3d anchor;
    String backendId = PhysicsBackends.MUJOCO;
    long substeps;
    double simulationTime;

    static PhysicsWorldState read(NbtCompound nbt, RegistryWrapper.WrapperLookup registries) {
        PhysicsWorldState state = new PhysicsWorldState();
        if (nbt.contains("backendId")) state.backendId = nbt.getString("backendId");
        if (nbt.contains("anchorX")) state.anchor = new Vec3d(nbt.getDouble("anchorX"),
            nbt.getDouble("anchorY"), nbt.getDouble("anchorZ"));
        state.substeps = nbt.getLong("substeps");
        state.simulationTime = nbt.getDouble("simulationTime");
        return state;
    }

    @Override public NbtCompound writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registries) {
        if (anchor != null) {
            nbt.putDouble("anchorX", anchor.x);
            nbt.putDouble("anchorY", anchor.y);
            nbt.putDouble("anchorZ", anchor.z);
        }
        nbt.putLong("substeps", substeps);
        nbt.putString("backendId", backendId);
        nbt.putDouble("simulationTime", simulationTime);
        return nbt;
    }
}
