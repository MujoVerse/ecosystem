package dev.mujobots.api;

import net.fabricmc.loader.api.FabricLoader;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Immutable, robot-keyed providers. Constructible independently for fixtures. */
public final class BallSkills {
    public static final String ENTRYPOINT = "mujobots:ball_skill";
    private final Map<String, Map<String, BallSkillProvider>> providers;

    public BallSkills(Iterable<? extends BallSkillProvider> entries) {
        Map<String, Map<String, BallSkillProvider>> found = new LinkedHashMap<>();
        for (BallSkillProvider provider : entries) {
            String id = provider.robotId();
            if (id == null || !id.matches("[a-z][a-z0-9_]*") || provider.id() == null || !provider.id().matches("[a-z][a-z0-9_.:-]*"))
                throw new IllegalArgumentException("Invalid ball skill provider identity");
            if (found.computeIfAbsent(id, ignored -> new LinkedHashMap<>()).putIfAbsent(provider.id(), provider) != null)
                throw new IllegalArgumentException("Duplicate ball skill provider " + provider.id() + " for robot " + id);
        }
        found.replaceAll((id, values) -> Map.copyOf(values));
        providers = Map.copyOf(found);
    }

    public Optional<BallSkillProvider> provider(String robotId) {
        return provider(robotId, "default");
    }
    public Optional<BallSkillProvider> provider(String robotId, String providerId) {
        return Optional.ofNullable(providers.getOrDefault(robotId, Map.of()).get(providerId));
    }
    public Optional<BallSkillProvider> provider(RobotDefinition definition) {
        return provider(definition.id(), definition.string("football_provider", "default")).filter(p -> p.supports(definition));
    }
    public Map<String, BallSkillProvider> providers(String robotId) { return providers.getOrDefault(robotId, Map.of()); }
    public FootballCapabilities capabilities(RobotDefinition definition,RobotCapabilities embedded) {
        return provider(definition).map(p->p.capabilities(definition)).orElseGet(()->
            definition.string("football_provider","default").equals("default")?FootballCapabilities.shooting(embedded):FootballCapabilities.NONE);
    }

    public static BallSkills installed() { return Installed.INSTANCE; }

    private static final class Installed {
        private static final BallSkills INSTANCE = new BallSkills(FabricLoader.getInstance()
            .getEntrypointContainers(ENTRYPOINT, BallSkillProvider.class).stream()
            .sorted(Comparator.comparing(entry -> entry.getProvider().getMetadata().getId()))
            .map(entry -> entry.getEntrypoint()).toList());
    }
}
