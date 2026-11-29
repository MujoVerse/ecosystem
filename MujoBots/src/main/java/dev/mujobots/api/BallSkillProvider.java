package dev.mujobots.api;

/** Fabric entrypoint "mujobots:ball_skill". Discovery must not load policy assets. */
public interface BallSkillProvider {
    String robotId();
    /** Multiple explicitly named providers may target the same physical robot. */
    default String id() { return "default"; }
    /** Match selected motion/joint contracts without loading policy assets. */
    default boolean supports(RobotDefinition definition) { return robotId().equals(definition.id()); }
    default FootballCapabilities capabilities(RobotDefinition definition) {
        var metadata = definition.data().getAsJsonObject("capabilities");
        if (metadata == null || !metadata.has("shotSpeed")) return FootballCapabilities.NONE;
        var range = metadata.getAsJsonArray("shotSpeed");
        double low = range.get(0).getAsDouble(), high = range.get(1).getAsDouble();
        return high > 0 ? new FootballCapabilities(java.util.Map.of(FootballAction.SHOOT,
            new FootballCapabilities.Speed(low, high))) : FootballCapabilities.NONE;
    }
    /** A fresh controller for one entity; never share mutable controller state. */
    BallSkill create(RobotDefinition definition);
}
