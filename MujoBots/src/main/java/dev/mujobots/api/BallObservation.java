package dev.mujobots.api;
import java.util.UUID;
import net.minecraft.util.math.Vec3d;
/** Same-step native ball state expressed in Minecraft world coordinates. */
public record BallObservation(UUID id,Vec3d position,Vec3d velocity) {}
