package dev.mujobots.api;
import net.minecraft.entity.Entity;
/** Exclusive transient controller source, owned by the server thread. */
public interface RobotControlSource {
    void beforeStep(RobotControlContext context);
    /** Called only after the semantic commands have actually fed native controls. */
    default void controlsApplied(long nativeStep) {}
    default void afterTick(RobotObservation observation) {}
    default void released(String reason) {}
    default boolean permitsPassenger(Entity passenger) {return false;}
    default void passengerRemoved(Entity passenger) {}
}
