package dev.mujobots.api;

import java.util.*;

/** Trusted registered observation vocabulary. Values use the policy's state dtype. */
@FunctionalInterface
public interface ObservationTerm {
    double[] read(Context context);
    record Context(double[] angularVelocity,double[] gravity,double[] linearVelocity,
                   double[] jointPositionRelative,double[] jointVelocity,double[] lastAction,double[] command) {}
    Map<String,ObservationTerm> REGISTRY = new LinkedHashMap<>();
    static void register(String name,ObservationTerm term) {
        if(REGISTRY.putIfAbsent(name,Objects.requireNonNull(term))!=null)
            throw new IllegalArgumentException("Duplicate observation term "+name);
    }
    static ObservationTerm get(String name) {
        var term=REGISTRY.get(name);
        if(term==null)throw new IllegalArgumentException("policy: unregistered observation term "+name);
        return term;
    }
    static void registerDefaults() {
        if(REGISTRY.containsKey("base_ang_vel"))return;
        register("base_ang_vel",Context::angularVelocity);register("gyro",Context::angularVelocity);
        register("projected_gravity",Context::gravity);
        register("base_lin_vel",Context::linearVelocity);register("local_linvel",Context::linearVelocity);
        register("joint_pos_rel",Context::jointPositionRelative);register("joint_vel",Context::jointVelocity);
        register("last_action",Context::lastAction);register("command",Context::command);
    }
}
