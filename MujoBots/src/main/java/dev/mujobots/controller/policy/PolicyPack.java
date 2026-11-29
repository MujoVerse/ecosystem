package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.pack.*;
import net.fabricmc.loader.api.FabricLoader;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Accepted pack resources only. Client metadata never initializes ONNX. */
public final class PolicyPack {
    public final String root;
    public final String contractId;
    public final PolicySpec spec;
    private Path model;
    public PolicyPack(RobotDefinition definition) {
        root="assets/mujobots/"+definition.root();
        spec=new PolicySpec(json(definition.string("policy","policy.json")));
        contractId=BoosterRecoveryPolicy.sha256(spec.data.toString().getBytes(StandardCharsets.UTF_8));
    }
    private JsonObject json(String name) {
        try(var input=resource(name)){return JsonParser.parseReader(new InputStreamReader(input,StandardCharsets.UTF_8)).getAsJsonObject();}
        catch(IOException error){throw new IllegalStateException(error);}
    }
    public InputStream resource(String name) {
        var input=RobotPacks.resource(root+PackValidator.path(name));
        if(input==null)throw new IllegalStateException("Missing policy asset "+root+name);return input;
    }
    public synchronized Path modelPath() {
        if(model==null)model=extractModel("models");
        return model;
    }
    /** The thumbnail worker must not write files the simulation can be reading. */
    public Path previewModelPath() {
        return extractModel("item-models");
    }
    private Path extractModel(String cacheDirectory) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update(spec.data.toString().getBytes(StandardCharsets.UTF_8));
            for(String name:PolicySpec.strings(spec.data,"model_files"))
                try(var input=resource(name)){digest.update(input.readAllBytes());}
            String key=HexFormat.of().formatHex(digest.digest()).substring(0,16);
            var directory=FabricLoader.getInstance().getGameDir().resolve(".mujobots").resolve(cacheDirectory).resolve(spec.id+"-"+key);
            for(String name:PolicySpec.strings(spec.data,"model_files")) {
                Path target=directory.resolve(PackValidator.path(name));Files.createDirectories(target.getParent());
                try(var input=resource(name)) {
                    byte[] bytes=input.readAllBytes();
                    if(!Files.isRegularFile(target)||!Arrays.equals(bytes,Files.readAllBytes(target)))Files.write(target,bytes);
                }
            }
            return directory.resolve(spec.mjcf);
        }catch(IOException|NoSuchAlgorithmException error){throw new IllegalStateException("Cannot extract policy model "+spec.id,error);}
    }
}
