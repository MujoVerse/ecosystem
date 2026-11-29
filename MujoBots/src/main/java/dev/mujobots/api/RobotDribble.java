package dev.mujobots.api;

import net.minecraft.util.math.Vec3d;
import java.nio.file.Path;

/**
 * Optional reference-motion/ball-plant capability, not part of the controller SPI.
 * forwardReference/phase describe a reference-motion controller; configurePlant
 * selects an optional ball plant before native initialization. Plain walking
 * policies do not implement this interface.
 */
public interface RobotDribble {
    void forwardReference(String name);
    double phase(String reference);
    void clearForwardPhase();
    String currentReference();
    double referenceFrame();
    double worldHeading();
    void configurePlant(Path bundle);
    void request(BallObservation ball, Vec3d direction, double speed, double floorHeight);
    boolean active();
    long inferences();
}
