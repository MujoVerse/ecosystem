package dev.mujocraft.api;

import java.nio.file.Path;
import java.util.Objects;

/** A complete on-disk MJCF package, attached by subtree with an instance-stable prefix. */
public record RobotModel(String prefix, Path mjcf, String rootBody) {
    public RobotModel {
        Objects.requireNonNull(prefix, "prefix");
        Objects.requireNonNull(mjcf, "mjcf");
        Objects.requireNonNull(rootBody, "rootBody");
    }

    public String qualified(String localName) { return prefix + localName; }
}
