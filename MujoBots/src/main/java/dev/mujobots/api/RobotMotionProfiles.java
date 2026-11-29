package dev.mujobots.api;

import com.google.gson.*;
import dev.mujobots.pack.PackValidator;
import java.util.*;

/** Selects control data without changing robot identity, model, joints or visuals. */
public final class RobotMotionProfiles {
    public record Profile(String id, String policy, String footballProvider) {}
    private RobotMotionProfiles() {}
    public static List<Profile> profiles(RobotDefinition definition) {
        if (!definition.data().has("motion")) return List.of(new Profile("default", definition.string("policy", "policy.json"), "default"));
        if (!definition.kind().equals("policy")) throw new IllegalArgumentException("Motion profiles require the policy kind");
        JsonObject motion = definition.data().getAsJsonObject("motion");
        var result = new ArrayList<Profile>(); var ids = new HashSet<String>();
        for (var item : motion.getAsJsonArray("profiles")) {
            var profile = item.getAsJsonObject(); String id = profile.get("id").getAsString();
            if (!id.matches("[a-z][a-z0-9_]*") || !ids.add(id)) throw new IllegalArgumentException("Invalid/duplicate motion profile " + id);
            String provider = profile.has("football_provider") ? profile.get("football_provider").getAsString() : "default";
            if (!provider.matches("[a-z][a-z0-9_.:-]*")) throw new IllegalArgumentException("Invalid football provider id");
            result.add(new Profile(id, PackValidator.path(profile.get("policy").getAsString()), provider));
        }
        String selected = motion.get("default").getAsString();
        if (!ids.contains(selected)) throw new IllegalArgumentException("Missing default motion profile");
        if (!result.stream().filter(p -> p.id().equals(selected)).findFirst().orElseThrow().policy().equals(definition.string("policy", "policy.json")))
            throw new IllegalArgumentException("Default motion profile must select the base policy");
        return List.copyOf(result);
    }
    public static String defaultId(RobotDefinition definition) {
        profiles(definition);
        return definition.data().has("motion") ? definition.data().getAsJsonObject("motion").get("default").getAsString() : "default";
    }
    public static RobotDefinition select(RobotDefinition definition, String requested) {
        String id = requested == null || requested.isEmpty() ? defaultId(definition) : requested;
        Profile profile = profiles(definition).stream().filter(p -> p.id().equals(id)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown motion profile " + id + " for " + definition.id()));
        JsonObject data = definition.data().deepCopy();
        data.addProperty("motion_profile", profile.id()); data.addProperty("football_provider", profile.footballProvider());
        if (definition.kind().equals("policy")) {
            data.addProperty("policy", profile.policy());
            data.getAsJsonObject("joints").addProperty("profile", profile.policy());
        }
        return new RobotDefinition(definition.id(), definition.kind(), definition.packId(), definition.root(), data);
    }
}
