package dev.mujobots.controller.t2;

import dev.mujobots.robot.DensePolicy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Immutable assets and pinned execution contract for the first robot package. */
public final class T2Pack {
    public static final String RESOURCE = "assets/mujobots/robots/t2/";
    private static final class DefaultPack { static final T2Pack INSTANCE = new T2Pack(); }
    public static T2Pack instance() { return DefaultPack.INSTANCE; }
    public final String resourceRoot;
    public final JsonObject manifest, parameters;
    public final double[] walkEnvelope;
    private final String robotId, speedProfile;
    private final String mjcf;
    private final JsonObject profile;
    public final String[] joints, bodies;
    public final int[] policyIndices;
    public final double[] defaults, kp, kd;
    public final DensePolicy walk;
    private Path extracted;

    private T2Pack() { this(RESOURCE,null); }
    public T2Pack(dev.mujobots.api.RobotDefinition definition) { this("assets/mujobots/" + definition.root(),definition.data()); }
    private T2Pack(String root,JsonObject data) {
        resourceRoot=root;
        if(data==null)data=json("robot.json");
        robotId=data.get("id").getAsString();
        speedProfile=dev.mujobots.api.RobotSpeedLimits.profile(
            new dev.mujobots.api.RobotDefinition(robotId,"builtin:t2","",root.substring("assets/mujobots/".length()),data));
        parameters=data.getAsJsonObject("parameters");
        manifest=json(parameters.get("manifest").getAsString());
        var jointData=data.getAsJsonObject("joints");
        profile=json(jointData.get("profile").getAsString());mjcf=data.get("mjcf").getAsString();
        walkEnvelope=data.getAsJsonObject("capabilities").getAsJsonArray("walk").asList().stream().mapToDouble(e->e.getAsDouble()).toArray();
        joints=strings(jointData.get("names").getAsString());bodies=strings("body_names");
        policyIndices=profile.getAsJsonArray("T2_POLICY_INDICES").asList().stream().mapToInt(e->e.getAsInt()).toArray();
        defaults=doubles("T2_DEFAULTS");kp=doubles("T2_KP");kd=doubles("T2_KD");
        walk=DensePolicy.load(resource(parameters.get("walk").getAsString()));
    }
    public double[] walkEnvelope() { return dev.mujobots.api.RobotSpeedLimits.resolve(robotId,speedProfile,walkEnvelope).values(); }

    public synchronized Path modelPath() {
        if (extracted != null) return extracted;
        String version = manifest.get("sourceModelSha256").getAsString().substring(0, 12);
        Path directory = FabricLoader.getInstance().getGameDir().resolve(".mujobots/models/" + resourceRoot.split("/")[3] + "-" + version);
        try {
            for (var item : manifest.getAsJsonArray("modelFiles")) {
                String name = item.getAsString();
                Path target = directory.resolve(name);
                Files.createDirectories(target.getParent());
                try (InputStream input = resource(name)) {
                    byte[] contents = input.readAllBytes();
                    if (!Files.isRegularFile(target) || !Arrays.equals(Files.readAllBytes(target), contents)) {
                        Files.write(target, contents);
                    }
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot extract bundled T2 package", failure);
        }
        extracted = directory.resolve(mjcf);
        return extracted;
    }

    public String[] qualify(String prefix, String[] names) {
        return Arrays.stream(names).map(name -> prefix + name).toArray(String[]::new);
    }

    private String[] strings(String key) { return profile.getAsJsonArray(key).asList().stream().map(e -> e.getAsString()).toArray(String[]::new); }
    private double[] doubles(String key) { return profile.getAsJsonArray(key).asList().stream().mapToDouble(e -> e.getAsDouble()).toArray(); }
    private JsonObject json(String name) {
        try (InputStream input = resource(name)) {
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException failure) { throw new IllegalStateException("Cannot read T2 " + name, failure); }
    }
    /** True when an optional resource is supplied by an installed pack. */
    public static boolean hasResource(dev.mujobots.api.RobotDefinition definition,String name) {
        return dev.mujobots.pack.RobotPacks.hasResource("assets/mujobots/"+definition.root()+name);
    }
    public InputStream resource(String name) {
        InputStream result = dev.mujobots.pack.RobotPacks.resource(resourceRoot + name);
        if (result == null) throw new IllegalStateException("Missing bundled T2 asset " + resourceRoot + name);
        return result;
    }
}
