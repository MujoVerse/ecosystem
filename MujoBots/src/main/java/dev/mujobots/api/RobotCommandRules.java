package dev.mujobots.api;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Scenario rules gate every controller at the physical execution boundary. Recovery stays robot-owned. */
public final class RobotCommandRules {
    public interface Rule {
        default boolean motionAllowed(UUID robot){return true;}
        default boolean ballTaskAllowed(UUID robot){return true;}
    }
    private static final List<Rule> RULES=new CopyOnWriteArrayList<>();
    private RobotCommandRules() {}
    public static void register(Rule rule){RULES.add(java.util.Objects.requireNonNull(rule));}
    public static boolean motionAllowed(UUID robot){return RULES.stream().allMatch(rule->rule.motionAllowed(robot));}
    public static boolean ballTaskAllowed(UUID robot){return RULES.stream().allMatch(rule->rule.ballTaskAllowed(robot));}
}
