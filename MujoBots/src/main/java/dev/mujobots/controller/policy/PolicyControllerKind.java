package dev.mujobots.controller.policy;

import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import java.util.*;

public final class PolicyControllerKind implements RobotControllerKind {
    private static final Map<String,PolicyPack> PACKS=new HashMap<>();
    public static synchronized PolicyPack pack(RobotDefinition definition) {
        String key=definition.packId()+":"+definition.root()+":"+definition.string("policy","policy.json");
        return PACKS.computeIfAbsent(key,root->new PolicyPack(definition));
    }
    @Override public String id(){return "policy";}
    @Override public RobotController create(RobotEntity entity,RobotDefinition definition){return new PolicyController(entity,definition);}
    @Override public RobotCapabilities capabilities(RobotDefinition definition){
        var selected=definition.data().has("motion_profile")?definition:RobotMotionProfiles.select(definition,"");
        var base=pack(selected).spec.capabilities;
        return RobotSpeedLimits.apply(selected,base.withFootball(BallSkills.installed().capabilities(selected,base)));
    }
    @Override public String runtimeFailure(){return dev.mujobots.controller.OnnxRuntimeSupport.failure();}
    @Override public boolean supportsRefereeReset(){return true;}
}
