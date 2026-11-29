package dev.mujocraft.vs;

import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

/**
 * Reflection onto the published Clockwork/Create jars (they are not on the dev compile classpath, see
 * build.gradle). Only state that the normal UI exposes is changed: the bearing's wrench-menu movement
 * mode and the Creative Motor's scroll-wheel speed.
 */
public final class ClockworkAccess {
    private ClockworkAccess() {}

    /** The VS ship of a running Clockwork physics bearing, or null while it is not assembled/loaded. */
    public static LoadedServerShip bearingShip(ServerWorld world, BlockPos bearingPos) {
        Object bearing = world.getBlockEntity(bearingPos);
        if (bearing == null) return null;
        try {
            if (!(boolean) bearing.getClass().getMethod("isRunning").invoke(bearing)) return null;
            long id = (long) bearing.getClass().getMethod("getShiptraptionID").invoke(bearing);
            return VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips().getById(id);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Pinned Clockwork bearing API differs from published binary", failure);
        }
    }

    /** Same value change as choosing UNLOCKED (continuous speed drive) in the bearing's wrench menu. */
    public static void selectSpeedDrivenMode(ServerWorld world, BlockPos bearingPos) {
        Object bearing = world.getBlockEntity(bearingPos);
        try {
            Object mode = bearing.getClass().getMethod("getMovementMode").invoke(bearing);
            Class<?> modes = Class.forName("org.valkyrienskies.clockwork.platform.api.ContraptionController$LockedMode");
            int ordinal = ((Enum<?>) modes.getField("UNLOCKED").get(null)).ordinal();
            mode.getClass().getMethod("setValue", int.class).invoke(mode, ordinal);
        } catch (ReflectiveOperationException | NullPointerException failure) {
            throw new IllegalStateException("Cannot select existing Clockwork speed-driven mode", failure);
        }
    }

    /** Same value change as scrolling the Create Creative Motor's speed. */
    public static void setMotorSpeed(ServerWorld world, BlockPos motorPos, int rpm) {
        Object motor = world.getBlockEntity(motorPos);
        try {
            Object speed = motor.getClass().getField("generatedSpeed").get(motor);
            speed.getClass().getMethod("setValue", int.class).invoke(speed, rpm);
        } catch (ReflectiveOperationException | NullPointerException failure) {
            throw new IllegalStateException("Pinned Create speed-setting API changed", failure);
        }
    }

    public static int motorSpeed(ServerWorld world, BlockPos motorPos) {
        Object motor = world.getBlockEntity(motorPos);
        try {
            Object speed = motor.getClass().getField("generatedSpeed").get(motor);
            return ((Number) speed.getClass().getMethod("getValue").invoke(speed)).intValue();
        } catch (ReflectiveOperationException | NullPointerException failure) {
            throw new IllegalStateException("Pinned Create speed-setting API changed", failure);
        }
    }
}
