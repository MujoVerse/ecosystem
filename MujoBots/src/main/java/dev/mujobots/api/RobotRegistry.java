package dev.mujobots.api;

import com.google.gson.JsonParser;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.exhibit.ExhibitContent;
import dev.mujobots.pack.RobotPacks;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One catalogue for installed live robots and display-only exhibits. */
public final class RobotRegistry {
    private static Map<String, RobotDefinition> robots;
    private static Map<String, String> knownPacks;
    private RobotRegistry() {}
    public static synchronized Collection<RobotDefinition> all() {
        if (robots == null) {
            RobotPacks.discover();
            var loaded = new LinkedHashMap<String, RobotDefinition>();
            for (var entry : RobotPacks.entries()) {
                String path = "assets/mujobots/" + entry.root() + "robot.json";
                try (var input = RobotPacks.resource(path)) {
                    if (input == null) throw new IllegalStateException("Missing " + path);
                    var data = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
                    loaded.put(entry.id(), new RobotDefinition(entry.id(), entry.kind(), RobotPacks.owner(entry.id()), entry.root(), data));
                } catch (java.io.IOException error) { throw new IllegalStateException("Cannot read " + path, error); }
            }
            robots = Collections.unmodifiableMap(loaded);
        }
        return robots.values();
    }
    public static RobotDefinition get(String id) { all(); return robots.get(id); }
    public static String id(Entity entity) {
        if(entity instanceof RobotEntity robot)return robot.robotId();
        if(entity instanceof dev.mujobots.exhibit.ExhibitEntity exhibit)return exhibit.robotId();
        return net.minecraft.entity.EntityType.getId(entity.getType()).toString();
    }
    public static List<RobotDefinition> creativeOrder() {
        return all().stream().sorted(Comparator.comparing((RobotDefinition r) -> !r.live())
            .thenComparing(RobotDefinition::category).thenComparing(RobotDefinition::id)).toList();
    }
    public static String packFor(String id) {
        var installed = get(id);
        if (installed != null) return installed.packId();
        if (knownPacks == null) {
            var known = new LinkedHashMap<String, String>();
            try (var input = RobotRegistry.class.getResourceAsStream("/assets/mujobots/robot-catalogue.json")) {
                if (input != null) JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))
                    .getAsJsonObject().entrySet().forEach(e -> known.put(e.getKey(), e.getValue().getAsString()));
            } catch (java.io.IOException error) { throw new IllegalStateException(error); }
            knownPacks = Map.copyOf(known);
        }
        return knownPacks.getOrDefault(id, "");
    }
    public static Text missingMessage(String id) {
        return missingMessage(id, packFor(id));
    }
    public static Text missingMessage(String id, String pack) {
        return pack == null || pack.isEmpty() ? Text.translatable("message.mujobots.robot.unknown", id)
            : Text.translatable("message.mujobots.pack.required", pack, id);
    }
    public static RobotEntity create(ServerWorld world, String id) {
        return create(world,id,"");
    }
    public static RobotEntity create(ServerWorld world, String id,String motion) {
        var definition = get(id);
        if (definition == null) throw new IllegalArgumentException(missingMessage(id).getString());
        if (!definition.live()) throw new IllegalArgumentException("Robot "+id+" is a display exhibit, not a live robot");
        String failure = RobotControllerKinds.get(definition.kind()).runtimeFailure();
        if (failure != null) throw new IllegalStateException(failure);
        var robot = new RobotEntity(MujoBots.ROBOT, world);
        RobotMotionProfiles.select(definition,motion);
        robot.configure(id,motion);
        if(!robot.packAvailable())throw new IllegalStateException(robot.getName().getString());
        return robot;
    }
    public static Entity spawn(ServerWorld world, String id, Vec3d feet, float yaw) {
        var definition = get(id);
        if (definition == null) throw new IllegalArgumentException(missingMessage(id).getString());
        if (!definition.live()) return ExhibitContent.spawn(world, id, null, feet, yaw, 1);
        return spawnLive(world,id,feet,yaw);
    }
    public static RobotEntity spawnLive(ServerWorld world, String id, Vec3d feet, float yaw) {
        return spawnLive(world,id,feet,yaw,"");
    }
    public static RobotEntity spawnLive(ServerWorld world,String id,Vec3d feet,float yaw,String motion) {
        var robot=create(world,id,motion);
        robot.spawnAt(feet,yaw);
        world.spawnEntity(robot);
        return robot;
    }
}
