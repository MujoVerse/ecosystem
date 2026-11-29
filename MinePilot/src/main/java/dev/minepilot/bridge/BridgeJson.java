package dev.minepilot.bridge;

import com.google.gson.*;
import dev.mujobots.api.*;
import net.minecraft.util.math.Vec3d;

final class BridgeJson {
    static final Gson GSON=new GsonBuilder().serializeNulls().create();
    private BridgeJson() {}
    static JsonObject object(Object... pairs) {
        JsonObject out=new JsonObject();
        for(int i=0;i<pairs.length;i+=2) out.add((String)pairs[i],GSON.toJsonTree(pairs[i+1]));
        return out;
    }
    static JsonArray position(Vec3d p) {return GSON.toJsonTree(new double[]{p.x,p.y,p.z}).getAsJsonArray();}
    static JsonObject observation(RobotObservation o) {
        return object("robot",o.robotId().toString(),"root_position",position(o.rootPosition()),"yaw",o.yaw(),
            "local_vx",o.localVx(),"local_vy",o.localVy(),"upright",o.upright(),"physics_steps",o.physicsSteps(),
            "world_substeps",o.worldSubsteps(),"native_step",o.worldSubsteps(),"native_time",o.nativeTime(),
            "head_yaw",o.headYaw(),"head_pitch",o.headPitch(),"yaw_rate",o.yawRate(),
            "recovery",o.recovery(),"proprioception",o.proprioception());
    }
    static String string(JsonObject o,String key) {
        if(!o.has(key)||!o.get(key).isJsonPrimitive()||!o.getAsJsonPrimitive(key).isString()) throw new IllegalArgumentException(key+" must be a string");
        return o.get(key).getAsString();
    }
    static double number(JsonObject o,String key) {
        if(!o.has(key)||!o.get(key).isJsonPrimitive()||!o.getAsJsonPrimitive(key).isNumber()) throw new IllegalArgumentException(key+" must be a number");
        double n=o.get(key).getAsDouble();if(!Double.isFinite(n)) throw new IllegalArgumentException(key+" must be finite");return n;
    }
}
