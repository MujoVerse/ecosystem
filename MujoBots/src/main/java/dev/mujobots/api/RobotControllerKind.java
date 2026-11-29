package dev.mujobots.api;

import dev.mujobots.entity.RobotEntity;

/** Fabric entrypoint "mujobots:controller_kind". Discovery must not run inference. */
public interface RobotControllerKind {
    String id();
    RobotController create(RobotEntity entity, RobotDefinition definition);
    RobotCapabilities capabilities(RobotDefinition definition);
    default boolean supportsAppearance() { return false; }
    default boolean supportsRefereeReset() { return false; }
    default void validatePack(java.nio.file.Path root, RobotDefinition definition) throws java.io.IOException {}
    default String runtimeFailure() { return null; }
}
