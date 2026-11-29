package dev.mujocraft;

import dev.mujocraft.entity.RagdollEntity;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.physics.PhysicsBackends;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.EntityDimensions;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MujoCraft implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("MujoCraft");
    public static final EntityType<StructureEntity> STRUCTURE = Registry.register(Registries.ENTITY_TYPE,
        Identifier.of("mujocraft", "structure"), FabricEntityTypeBuilder.<StructureEntity>create(SpawnGroup.MISC, StructureEntity::new)
            .dimensions(EntityDimensions.fixed(1, 1)).trackRangeChunks(10).trackedUpdateRate(1).build());
    public static final EntityType<RagdollEntity> RAGDOLL = Registry.register(Registries.ENTITY_TYPE,
        Identifier.of("mujocraft", "ragdoll"), EntityType.Builder.create(RagdollEntity::new, SpawnGroup.MISC)
            .dimensions(1, 2).maxTrackingRange(10).trackingTickInterval(1).disableSaving().disableSummon().build());

    @Override public void onInitialize() {
        try (PhysicsBackend backend = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            LOGGER.info("MujoCraft initialized with {} {}", backend.id(), backend.engineVersion());
        }
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> MujoCraftCommands.register(dispatcher));
        dev.mujocraft.item.PhysicsTools.init();
        dev.mujocraft.collision.CollisionSync.init();
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof StructureEntity body) PhysicsWorld.get(world).register(body);
            else if (entity instanceof RagdollEntity doll) PhysicsWorld.get(world).register(doll);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, world) -> {
            if (entity instanceof StructureEntity body) PhysicsWorld.unregisterIfPresent(world, body);
            else if (entity instanceof RagdollEntity doll) PhysicsWorld.unregisterIfPresent(world, doll);
        });
        ServerTickEvents.END_WORLD_TICK.register(PhysicsWorld::tickIfPresent);
        ServerWorldEvents.UNLOAD.register((server, world) -> PhysicsWorld.unload(world));
        ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> PhysicsWorld.terrainChanged(world));
        ServerChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> PhysicsWorld.terrainChanged(world));
    }
}
