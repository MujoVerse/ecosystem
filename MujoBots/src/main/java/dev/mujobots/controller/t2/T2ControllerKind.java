package dev.mujobots.controller.t2;

import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import java.util.LinkedHashMap;
import java.util.Map;

public final class T2ControllerKind implements RobotControllerKind {
    private static final Map<String,T2Pack> PACKS = new LinkedHashMap<>();
    /** Shared immutable assets for controllers and installed skill providers. */
    public static synchronized T2Pack pack(RobotDefinition definition) {
        return PACKS.computeIfAbsent(definition.root(), key -> new T2Pack(definition));
    }
    @Override public String id() { return "builtin:t2"; }
    @Override public boolean supportsAppearance() { return true; }
    @Override public boolean supportsRefereeReset() { return true; }
    @Override public RobotController create(RobotEntity entity, RobotDefinition definition) {
        return new T2RobotController(entity, definition);
    }
    @Override public void validatePack(java.nio.file.Path root,RobotDefinition definition)throws java.io.IOException {
        T2PackValidator.validate(root,definition);
    }
    @Override public RobotCapabilities capabilities(RobotDefinition definition) {
        var c=definition.data().getAsJsonObject("capabilities");
        var w=c.getAsJsonArray("walk");
        double[] h=c.has("head")?dev.mujobots.controller.policy.PolicySpec.numbers(c.get("head"),4):new double[4];
        double[] s=c.has("shotSpeed")?dev.mujobots.controller.policy.PolicySpec.numbers(c.get("shotSpeed"),2):new double[2];
        return RobotSpeedLimits.apply(definition,new RobotCapabilities(w.get(0).getAsDouble(),w.get(1).getAsDouble(),w.get(2).getAsDouble(),w.get(3).getAsDouble(),
            h[0],h[1],h[2],h[3],
            BallSkills.installed().provider(definition.id()).isPresent(),s[0],s[1],
            c.get("recovery").getAsBoolean(),false));
    }
}
