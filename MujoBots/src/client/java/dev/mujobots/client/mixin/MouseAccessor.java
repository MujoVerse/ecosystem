package dev.mujobots.client.mixin;

import net.minecraft.client.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Route scripted pointer input through vanilla Mouse and installed input hooks. */
@Mixin(Mouse.class)
public interface MouseAccessor {
    @Accessor("cursorDeltaX") double mujobots$deltaX();
    @Accessor("cursorDeltaY") double mujobots$deltaY();
    @Accessor("cursorDeltaX") void mujobots$deltaX(double value);
    @Accessor("cursorDeltaY") void mujobots$deltaY(double value);
    @Invoker("updateMouse") void mujobots$update(double seconds);
    @Invoker("onMouseButton") void mujobots$button(long window,int button,int action,int modifiers);
    @Invoker("onCursorPos") void mujobots$cursor(long window,double x,double y);
}
