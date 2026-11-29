package dev.mujobots.controller.g1;

import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import java.util.LinkedHashMap;
import java.util.Map;

public final class G1ControllerKind implements RobotControllerKind {
    private static final Map<String,G1Pack> PACKS = new LinkedHashMap<>();
    static synchronized G1Pack pack(RobotDefinition definition) {
        return PACKS.computeIfAbsent(definition.root(), key -> new G1Pack(definition));
    }
    @Override public String id() { return "builtin:g1"; }
    @Override public RobotController create(RobotEntity entity, RobotDefinition definition) {
        return new G1RobotController(entity, definition);
    }
    @Override public void validatePack(java.nio.file.Path root,RobotDefinition definition)throws java.io.IOException {
        G1PackValidator.validate(root,definition);
    }
    @Override public RobotCapabilities capabilities(RobotDefinition definition) {
        var pack=pack(definition);
        var c=definition.data().getAsJsonObject("capabilities");var w=c.getAsJsonArray("walk");
        double[] s=c.has("shotSpeed")?dev.mujobots.controller.policy.PolicySpec.numbers(c.get("shotSpeed"),2):new double[2];
        double[] effective=RobotSpeedLimits.resolve(definition.id(),RobotSpeedLimits.profile(definition),
            w.asList().stream().mapToDouble(e->e.getAsDouble()).toArray()).values();
        return new RobotCapabilities(pack.hasReference("backward")?effective[0]:0,effective[1],
            pack.hasReference("left")&&pack.hasReference("right")?effective[2]:0,effective[3],
            0,0,0,0,pack.hasReference("kick"),s[0],s[1],
            false,c.get("dribble").getAsBoolean()&&pack.hasReference("dribble"));
    }
    @Override public String runtimeFailure() {return dev.mujobots.controller.OnnxRuntimeSupport.failure();}
    @Override public boolean supportsRefereeReset(){return true;}
}
