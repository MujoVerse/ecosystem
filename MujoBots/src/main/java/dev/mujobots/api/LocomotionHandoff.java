package dev.mujobots.api;

import net.minecraft.nbt.NbtCompound;

/** Optional opaque locomotion checkpoint. Target/countdown handoff is used by ball skills. */
public interface LocomotionHandoff {
    NbtCompound locomotionState();
    void restoreLocomotion(NbtCompound state);
    default int controlCountdown() { return 0; }
    default double[] controlTargets() { return new double[0]; }
}
