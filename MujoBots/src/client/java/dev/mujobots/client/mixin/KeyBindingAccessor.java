package dev.mujobots.client.mixin;

import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The same press counter consumed by KeyBinding.wasPressed, addressed by binding identity. */
@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {
    @Accessor("pressed") void mujobots$pressed(boolean value);
    @Accessor("timesPressed") int mujobots$presses();
    @Accessor("timesPressed") void mujobots$presses(int value);
}
