package dev.mujobots.api.client;

import com.google.gson.JsonObject;
import dev.mujobots.client.ClientScript;
import net.minecraft.client.MinecraftClient;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Client-thread query for mods that accept scripted keys and mouse input. */
public final class ScriptedInput {
    private static final Map<String,Function<MinecraftClient,JsonObject>> OBSERVERS=new LinkedHashMap<>();
    private ScriptedInput() {}

    /** True while a validated input script runs, including setup before its first key/look step. */
    public static boolean active() {
        return ClientScript.inputActive();
    }

    /** Snapshots collected on the client thread, only while an opt-in capture script runs. */
    public static void registerObservation(String key, Function<MinecraftClient,JsonObject> probe) {
        if (OBSERVERS.putIfAbsent(key,probe)!=null) throw new IllegalArgumentException("Duplicate script observation: " + key);
    }

    public static JsonObject observations(MinecraftClient client) {
        JsonObject result=new JsonObject();
        OBSERVERS.forEach((key,probe)->{
            JsonObject value=probe.apply(client);
            if (value!=null) result.add(key,value);
        });
        return result;
    }
}
