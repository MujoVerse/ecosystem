package dev.mujobots;

import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.entity.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MujoBots implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("MujoBots");
    public static final EntityType<RobotEntity> ROBOT = Registry.register(Registries.ENTITY_TYPE, Identifier.of("mujobots","robot"),
        FabricEntityTypeBuilder.<RobotEntity>create(SpawnGroup.MISC,RobotEntity::new)
            .dimensions(EntityDimensions.fixed(1.2f,1.7f)).trackRangeChunks(10).trackedUpdateRate(1).disableSummon().build());
    public static final EntityType<FootballBallEntity> BALL = Registry.register(Registries.ENTITY_TYPE, Identifier.of("mujobots","football"),
        FabricEntityTypeBuilder.<FootballBallEntity>create(SpawnGroup.MISC,FootballBallEntity::new)
            .dimensions(EntityDimensions.fixed(.2f,.2f)).trackRangeChunks(10).trackedUpdateRate(1).build());
    public static final net.minecraft.world.GameRules.Key<net.minecraft.world.GameRules.BooleanRule> AUTO_GET_UP =
        net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry.register("mujobotsAutoGetUp",net.minecraft.world.GameRules.Category.MOBS,
            net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory.createBooleanRule(false));
    private static boolean noPackMessageSent;
    @Override public void onInitialize() {
        dev.mujobots.pack.RobotPacks.discover();
        dev.mujobots.api.RobotControllerKinds.all();
        RobotRegistry.all();
        try {
            dev.mujobots.api.RobotSpeedLimits.initialize(
                net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("mujobots/speed-limits.json"), RobotRegistry.all());
        } catch (java.io.IOException | RuntimeException error) {
            LOGGER.error("Cannot load robot speed limits; retaining packaged defaults until a successful reload", error);
        }
        dev.mujobots.exhibit.ExhibitContent.init();
        dev.mujobots.item.RobotItems.init();
        dev.mujobots.remote.RobotRemote.install();
        dev.mujobots.drone.DroneControl.install();
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{
            if (!noPackMessageSent && RobotRegistry.all().isEmpty() && handler.player.hasPermissionLevel(2)) {
                noPackMessageSent=true;
                handler.player.sendMessage(net.minecraft.text.Text.translatable("message.mujobots.no_packs"),false);
            }
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(dev.mujobots.recording.RobotRecordings::stopAll);
        ServerEntityEvents.ENTITY_LOAD.register((entity,world)->{
            if (packAvailable(entity) && ownEntity(entity) && entity instanceof PhysicsParticipant body)
                PhysicsWorld.get(world).register(body);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity,world)->{
            dev.mujobots.recording.RobotRecordings.flushSafely(entity,"robot_unload");
            if (!ownEntity(entity)) return;
            if (entity instanceof dev.mujobots.drone.DroneEntity drone) dev.mujobots.drone.DroneControl.unload(drone);
            if (entity instanceof ControllableRobot robot) robot.releaseControl("Robot unloaded");
            if (entity instanceof PhysicsParticipant body) PhysicsWorld.unregisterIfPresent(world,body);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher,access,environment)->dev.mujobots.command.RobotCommands.register(dispatcher));
        LOGGER.info("MujoBots core ready; installed robot packs: {}",dev.mujobots.pack.RobotPacks.installed());
    }
    public static boolean packAvailable(Entity entity) { return !(entity instanceof RobotEntity robot) || robot.packAvailable(); }
    private static boolean ownEntity(Entity entity) { return EntityType.getId(entity.getType()).getNamespace().equals("mujobots"); }
}
