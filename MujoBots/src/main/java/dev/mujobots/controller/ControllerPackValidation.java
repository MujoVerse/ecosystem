package dev.mujobots.controller;

import com.google.gson.*;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.pack.PackValidator;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** Shared file/layout checks for controller-kind validators; never runs inference. */
public final class ControllerPackValidation {
    public final JsonObject manifest, profile, parameters;
    public final String jointKey;
    private final Path root;
    private final String prefix;
    private final RobotDefinition definition;
    public ControllerPackValidation(Path root,RobotDefinition definition)throws IOException {
        this.root=root;this.definition=definition;prefix=PackValidator.ASSETS+definition.root();
        parameters=definition.parameters();
        manifest=json(parameter("manifest"));
        var joints=definition.data().getAsJsonObject("joints");
        profile=json(joints.get("profile").getAsString());jointKey=joints.get("names").getAsString();
        check(manifest.has("sourceModelSha256")&&manifest.get("sourceModelSha256").getAsString().matches("[a-f0-9]{64}"),"source model digest");
        check(manifest.has("modelFiles")&&manifest.get("modelFiles").isJsonArray(),"modelFiles");
        for(var name:manifest.getAsJsonArray("modelFiles"))file(name.getAsString());
        check(manifest.getAsJsonArray("modelFiles").asList().contains(definition.data().get("mjcf")),"MJCF must be included in modelFiles");
    }
    public static void check(boolean ok,String detail) {
        if(!ok)throw new IllegalArgumentException("schema: controller "+detail);
    }
    public String parameter(String key) {
        check(parameters.has(key)&&parameters.get(key).isJsonPrimitive()&&parameters.getAsJsonPrimitive(key).isString(),"missing parameter "+key);
        return PackValidator.path(parameters.get(key).getAsString());
    }
    public Path file(String name)throws IOException {
        Path path=root.resolve(prefix+PackValidator.path(name));
        check(Files.isRegularFile(path)&&Files.size(path)>0,"missing required file "+name);return path;
    }
    public JsonObject json(String name)throws IOException {
        try{return JsonParser.parseString(Files.readString(file(name))).getAsJsonObject();}
        catch(RuntimeException error){throw new IllegalArgumentException("schema: controller invalid "+name,error);}
    }
    public void strings(String key) {
        check(profile.has(key)&&profile.get(key).isJsonArray()&&!profile.getAsJsonArray(key).isEmpty(),"missing "+key);
        for(var value:profile.getAsJsonArray(key))check(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString(),"invalid "+key);
    }
    public void numbers(String key,int count) {
        check(profile.has(key)&&profile.get(key).isJsonArray()&&profile.getAsJsonArray(key).size()==count,"invalid "+key);
        for(var v:profile.getAsJsonArray(key))check(v.isJsonPrimitive()&&v.getAsJsonPrimitive().isNumber()&&Double.isFinite(v.getAsDouble()),"invalid "+key);
    }
    public void indices(String key,int length,int count) {
        check(profile.has(key)&&profile.get(key).isJsonArray()&&profile.getAsJsonArray(key).size()==length,"invalid "+key);
        Set<Integer> indices=new HashSet<>();
        for(var v:profile.getAsJsonArray(key)) {
            check(v.isJsonPrimitive()&&v.getAsJsonPrimitive().isNumber()&&v.getAsString().matches("[0-9]+")&&v.getAsInt()<count,"invalid "+key);
            indices.add(v.getAsInt());
        }
        check(indices.size()==length,"duplicate "+key);
    }
    public void visuals()throws IOException {
        var visuals=json(definition.visual().get("file").getAsString());
        check(visuals.has("meshes")&&visuals.get("meshes").isJsonArray()&&!visuals.getAsJsonArray("meshes").isEmpty(),"visual meshes");
        for(var mesh:visuals.getAsJsonArray("meshes")) {
            String name=PackValidator.path(mesh.getAsJsonObject().get("resource").getAsString());
            if(name.startsWith(PackValidator.ASSETS))check(Files.isRegularFile(root.resolve(name)),"missing visual "+name);
            else file(name);
        }
    }
}
