package dev.mujobots.api;

import com.google.gson.JsonObject;
import net.minecraft.text.Text;
import java.util.List;

/** Installed pack metadata, shared by commands, items, controllers and integrations. */
public record RobotDefinition(String id, String kind, String packId, String root, JsonObject data) {
    public boolean live() { return !kind.equals("exhibit"); }
    public String category() { return string("category", "robot"); }
    public String string(String key, String fallback) { return data.has(key) ? data.get(key).getAsString() : fallback; }
    public String name(String language) {
        if (!live()) return string(language.equals("zh") ? "nameZh" : "name", id);
        var names = data.getAsJsonObject("name");
        return names != null && names.has(language) ? names.get(language).getAsString() : id;
    }
    public Text displayName() {
        return Text.translatable("robot.mujobots.name", name("zh"), name("en"));
    }
    public JsonObject parameters() { return data.getAsJsonObject("parameters"); }
    public JsonObject visual() { return data.has("visual")&&data.get("visual").isJsonObject()?data.getAsJsonObject("visual"):null; }
    public double number(String key) { return data.get(key).getAsDouble(); }
    public List<String> names(String key) { return data.getAsJsonArray(key).asList().stream().map(e -> e.getAsString()).toList(); }
    public RobotCapabilities capabilities() {
        return live() ? RobotControllerKinds.get(kind).capabilities(this) : RobotCapabilities.NONE;
    }
    public boolean recovery() { return live() && capabilities().recovery(); }
    public boolean dribble() { return live() && capabilities().dribble(); }
}
