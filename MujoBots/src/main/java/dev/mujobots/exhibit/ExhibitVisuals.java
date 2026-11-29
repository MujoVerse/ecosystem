package dev.mujobots.exhibit;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import dev.mujobots.api.RobotDefinition;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** Resolves an optional visual source once, after all installed robot packs are known. */
public final class ExhibitVisuals {
    private ExhibitVisuals() {}

    /** Missing packs are ordinary fallback; incompatible attachments produce one diagnostic. */
    public static RobotDefinition resolve(String exhibit, List<String> poseBodies, JsonElement visual,
            Function<String, RobotDefinition> robots, Function<String, JsonObject> resources, Consumer<String> warn) {
        if (visual == null || visual.isJsonNull()) return null;
        String source = "<invalid>";
        try {
            if (!visual.getAsJsonObject().has("from")) return null;
            source = visual.getAsJsonObject().get("from").getAsString();
            RobotDefinition robot = robots.apply(source);
            if (robot == null || !robot.live() || robot.visual() == null) return null;
            JsonObject manifest = resources.apply("assets/mujobots/" + robot.root() + robot.visual().get("file").getAsString());
            List<String> missing = manifest.getAsJsonArray("meshes").asList().stream()
                .map(mesh -> mesh.getAsJsonObject().get("body").getAsString()).distinct()
                .filter(body -> !poseBodies.contains(body)).toList();
            if (!missing.isEmpty()) throw new IllegalArgumentException("visual bodies absent from exhibit poses: " + missing);
            return robot;
        } catch (RuntimeException failure) {
            warn.accept("Exhibit " + exhibit + " cannot borrow visuals from " + source + ": " + failure.getMessage()
                + "; using its own meshes");
            return null;
        }
    }
}
