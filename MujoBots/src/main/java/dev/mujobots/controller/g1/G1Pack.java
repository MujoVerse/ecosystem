package dev.mujobots.controller.g1;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The pinned G1 physical package and its independently licensed SONIC assets. */
public final class G1Pack {
    public static final String RESOURCE = "assets/mujobots/robots/g1/";
    private static final class DefaultPack { static final G1Pack INSTANCE = new G1Pack(); }
    public static G1Pack instance() { return DefaultPack.INSTANCE; }
    public final String resourceRoot;
    public final JsonObject manifest, profile, parameters;
    public final double[] walkEnvelope;
    private final String robotId, speedProfile;
    private final String mjcf;
    public final String[] joints, bodies;
    public final double[] defaults, kp, kd, scale;
    public final int[] mjToLab, labToMj;
    public final double rootHeight;
    private Path extracted;
    private Map<String, G1Reference> references;

    private G1Pack() { this(RESOURCE,null); }
    public G1Pack(dev.mujobots.api.RobotDefinition definition) { this("assets/mujobots/" + definition.root(),definition.data()); }
    private G1Pack(String root,JsonObject data) {
        resourceRoot=root;
        if(data==null)data=json("robot.json");
        robotId=data.get("id").getAsString();
        speedProfile=dev.mujobots.api.RobotSpeedLimits.profile(
            new dev.mujobots.api.RobotDefinition(robotId,"builtin:g1","",root.substring("assets/mujobots/".length()),data));
        parameters=data.getAsJsonObject("parameters");
        manifest=json(parameters.get("manifest").getAsString());
        var jointData=data.getAsJsonObject("joints");
        profile=json(jointData.get("profile").getAsString());mjcf=data.get("mjcf").getAsString();
        walkEnvelope=data.getAsJsonObject("capabilities").getAsJsonArray("walk").asList().stream().mapToDouble(e->e.getAsDouble()).toArray();
        joints=strings(jointData.get("names").getAsString());bodies=strings("bodies");
        defaults=doubles("default_angles");kp=doubles("kps");kd=doubles("kds");scale=doubles("g1_action_scale");
        mjToLab=integers("mujoco_to_isaaclab");labToMj=integers("isaaclab_to_mujoco");rootHeight=profile.get("rootHeight").getAsDouble();
    }
    public double[] walkEnvelope() { return dev.mujobots.api.RobotSpeedLimits.resolve(robotId,speedProfile,walkEnvelope).values(); }

    public synchronized Path modelPath() {
        if (extracted != null) return extracted;
        String version = manifest.get("sourceModelSha256").getAsString().substring(0,12);
        Path directory = FabricLoader.getInstance().getGameDir().resolve(".mujobots/models/"+resourceRoot.split("/")[3]+"-"+version);
        try {
            for (var item : manifest.getAsJsonArray("modelFiles")) {
                String name = item.getAsString();
                Path target = directory.resolve(name);
                Files.createDirectories(target.getParent());
                try (InputStream input = resource(name)) {
                    byte[] contents = input.readAllBytes();
                    if (!Files.isRegularFile(target) || !Arrays.equals(Files.readAllBytes(target),contents)) Files.write(target,contents);
                }
            }
        } catch (IOException error) { throw new IllegalStateException("Cannot extract G1 physical package",error); }
        return extracted = directory.resolve(mjcf);
    }

    private void loadReferences() {
        if (references == null) {
            references = new LinkedHashMap<>();
            com.google.gson.JsonObject motions = json(parameters.get("motions").getAsString()).deepCopy();
            // Installed packs may supply additional semantic motion references.
            if (dev.mujobots.pack.RobotPacks.hasResource(resourceRoot + "motions-extra.json")) {
                for (var extra : json("motions-extra.json").entrySet()) motions.add(extra.getKey(), extra.getValue());
            }
            for (var entry : motions.entrySet()) {
                JsonObject description = entry.getValue().getAsJsonObject();
                try (InputStream input = resource(description.get("resource").getAsString())) {
                    references.put(entry.getKey(), G1Reference.read(entry.getKey(),description,input));
                } catch (IOException error) { throw new IllegalStateException("Cannot read G1 reference "+entry.getKey(),error); }
            }
        }
    }

    /** Optional directional skills are advertised only when actually packaged. */
    public synchronized boolean hasReference(String name) {
        loadReferences();
        return references.containsKey(name);
    }

    public synchronized Set<String> referenceNames() {
        loadReferences();
        return Set.copyOf(references.keySet());
    }

    public synchronized G1Reference reference(String name) {
        loadReferences();
        G1Reference reference = references.get(name);
        if (reference == null) throw new IllegalArgumentException("Unknown G1 reference "+name);
        return reference;
    }

    public String[] qualify(String prefix, String[] names) {return Arrays.stream(names).map(name -> prefix+name).toArray(String[]::new);}
    private String[] strings(String key) {return profile.getAsJsonArray(key).asList().stream().map(item -> item.getAsString()).toArray(String[]::new);}
    private double[] doubles(String key) {return profile.getAsJsonArray(key).asList().stream().mapToDouble(item -> item.getAsDouble()).toArray();}
    private int[] integers(String key) {return profile.getAsJsonArray(key).asList().stream().mapToInt(item -> item.getAsInt()).toArray();}
    private JsonObject json(String name) {
        try (InputStream input = resource(name)) {return JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();}
        catch (IOException error) {throw new IllegalStateException("Cannot read G1 "+name,error);}
    }
    public InputStream resource(String name) {
        InputStream stream = dev.mujobots.pack.RobotPacks.resource(resourceRoot+name);
        if (stream == null) throw new IllegalStateException("Missing G1 asset "+name);
        return stream;
    }
}
