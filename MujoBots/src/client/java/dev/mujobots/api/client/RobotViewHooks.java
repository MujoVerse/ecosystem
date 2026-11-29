package dev.mujobots.api.client;

import net.minecraft.entity.Entity;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Client-side rendering integration for optional player camera providers. */
public final class RobotViewHooks {
    private static final List<Predicate<Entity>> HEAD_HIDDEN=new ArrayList<>();
    private static final List<Predicate<Entity>> BODY_HIDDEN=new ArrayList<>();
    private static final List<java.util.function.BooleanSupplier> PLAYER_CAMERA=new ArrayList<>();
    private RobotViewHooks(){}
    public static void registerHeadVisibility(Predicate<Entity> hidden){HEAD_HIDDEN.add(hidden);}
    public static boolean hideHead(Entity robot){
        for(Predicate<Entity> predicate:HEAD_HIDDEN)if(predicate.test(robot))return true;
        return false;
    }
    public static void registerBodyVisibility(Predicate<Entity> hidden){BODY_HIDDEN.add(hidden);}
    public static boolean hideBody(Entity body){
        for(Predicate<Entity> predicate:BODY_HIDDEN)if(predicate.test(body))return true;
        return false;
    }
    public static void registerPlayerCamera(java.util.function.BooleanSupplier active){PLAYER_CAMERA.add(active);}
    public static boolean playerCameraActive(){
        for(var camera:PLAYER_CAMERA)if(camera.getAsBoolean())return true;
        return false;
    }
}
