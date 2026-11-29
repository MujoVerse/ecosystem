package dev.mujocraft.vs;

import dev.mujocraft.physics.Frames;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.entity.Entity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.primitives.AABBdc;
import org.joml.primitives.AABBic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.api.ValkyrienSkies;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class MujoCraftVs implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("mujocraft_vs");
    private record Registration(RegistryKey<World> world, long ship) {}
    private record ProbeEntity(Entity entity, long ship) {}
    private static final Map<VsContactAttachment, Registration> LIVE = new ConcurrentHashMap<>();
    private static final Map<UUID, ProbeEntity> PROBE_ENTITIES = new ConcurrentHashMap<>();
    public static final Item CONTACT_PROBE = new Item(new Item.Settings().maxCount(1)) {
        @Override public ActionResult useOnBlock(ItemUsageContext context) {
            if (context.getWorld().isClient) return ActionResult.SUCCESS;
            ServerWorld world = (ServerWorld) context.getWorld();
            LoadedServerShip ship = VSGameUtilsKt.getLoadedShipManagingPos(world, context.getBlockPos());
            if (ship == null) {
                LOGGER.warn("Contact probe found no loaded VS owner at {} in {}", context.getBlockPos(), world.getRegistryKey().getValue());
                if (context.getPlayer() != null) context.getPlayer().sendMessage(
                    Text.literal("Assemble a VS2 ship with the existing tools, then use the probe on it."), true);
                return ActionResult.FAIL;
            }
            if (context.getPlayer() != null && context.getPlayer().isSneaking()) {
                int removed = clear(world, ship);
                context.getPlayer().sendMessage(Text.literal("Removed " + removed + " MuJoCo bodies from VS ship " + ship.getId()), true);
                return ActionResult.CONSUME;
            }
            VsContactAttachment attachment;
            try {
                attachment = attach(world, ship, context.getBlockPos());
            } catch (IllegalArgumentException failure) {
                LOGGER.warn("Contact probe rejected ship {}: {}", ship.getId(), failure.getMessage());
                if (context.getPlayer() != null) context.getPlayer().sendMessage(Text.literal(failure.getMessage()), true);
                return ActionResult.FAIL;
            }
            if (context.getPlayer() != null) context.getPlayer().sendMessage(Text.literal("MuJoCo body "
                + attachment.bodies.size() + " added to VS ship " + ship.getId() + " (sneak-use to clear)"), true);
            return ActionResult.CONSUME;
        }
    };

    @Override public void onInitialize() {
        var api = ValkyrienSkies.api();
        api.registerAttachment(api.newAttachmentRegistrationBuilder(VsContactAttachment.class)
            .key("mujocraft_vs:contact_probe").useJacksonSerializer().build());
        api.registerAttachment(api.newAttachmentRegistrationBuilder(ShipImpulseAttachment.class)
            .key("mujocraft_vs:hammer_impulses").useTransientSerializer().build());
        Registry.register(Registries.ITEM, new Identifier("mujocraft_vs", "contact_probe"), CONTACT_PROBE);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> entries.add(CONTACT_PROBE));
        PhysicsHammer.register();
        DemoScenes.register();
        ServerTickEvents.END_WORLD_TICK.register(MujoCraftVs::tick);
        ServerWorldEvents.UNLOAD.register((server, world) -> LIVE.entrySet().removeIf(entry -> {
            if (!entry.getValue().world().equals(world.getRegistryKey())) return false;
            entry.getKey().close();
            return true;
        }));
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (!ProbeDisplays.isProbeEntity(entity)) return;
            for (String tag : entity.getCommandTags()) {
                if (!tag.startsWith(ProbeDisplays.OWNER_TAG)) continue;
                PROBE_ENTITIES.put(entity.getUuid(), new ProbeEntity(entity,
                    Long.parseLong(tag.substring(ProbeDisplays.OWNER_TAG.length()))));
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, world) -> PROBE_ENTITIES.remove(entity.getUuid()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            LIVE.keySet().forEach(VsContactAttachment::close);
            LIVE.clear();
            PROBE_ENTITIES.clear();
            DemoScenes.reset();
        });
    }

    /** Probe item behaviour: a 0.5 m, 40 kg gold body just above the clicked ship block. */
    public static VsContactAttachment attach(ServerWorld world, LoadedServerShip ship, BlockPos clicked) {
        Vector3d spawn = ship.getTransform().getShipToWorld().transformPosition(
            new Vector3d(clicked.getX() + 0.5, clicked.getY() + 1.0, clicked.getZ() + 0.5)).add(0, 0.65, 0);
        return spawnBody(world, ship, spawn, "minecraft:gold_block", ContactScene.DEFAULT_PROBE.halfExtent(),
            ContactScene.DEFAULT_PROBE.mass(), new Vector3d());
    }

    /**
     * Add a MuJoCo box to the selected ship's contact scene. Game thread: captures the actual block
     * collision shapes now; no Minecraft reads occur in physTick.
     */
    public static VsContactAttachment spawnBody(ServerWorld world, LoadedServerShip ship, Vector3dc center,
                                                String block, double halfExtent, double mass, Vector3dc velocity) {
        VsContactAttachment.ShipShape shape = captureShape(world, ship);
        VsContactAttachment attachment = ship.getAttachment(VsContactAttachment.class);
        boolean fresh = attachment == null || attachment.failure != null;
        if (fresh) {
            if (attachment != null) clear(world, ship);
            attachment = new VsContactAttachment();
            Vector3dc pivot = ship.getTransform().getPositionInWorld();
            attachment.anchor = new double[] {Math.floor(pivot.x()), Math.floor(pivot.y()), Math.floor(pivot.z())};
        }
        double[] a = attachment.anchor;
        double[] position = Frames.toMujoco(center.x() - a[0], center.y() - a[1], center.z() - a[2]);
        double[] v = Frames.toMujoco(velocity.x(), velocity.y(), velocity.z());
        var body = new VsContactAttachment.Body(block, halfExtent, mass,
            new double[] {position[0], position[1], position[2], 1, 0, 0, 0, v[0], v[1], v[2], 0, 0, 0});
        // Validate (capacity) before creating entities or touching the running simulation.
        attachment.addBody(body, shape);
        ProbeDisplays.spawn(world, attachment, body, ship.getId());
        if (fresh) {
            VsContactAttachment previous = ship.getAttachment(VsContactAttachment.class);
            ship.setAttachment(attachment);
            if (previous != null) { previous.close(); LIVE.remove(previous); }
        }
        LIVE.put(attachment, new Registration(world.getRegistryKey(), ship.getId()));
        LOGGER.info("MuJoCo body {} ({} kg) added to real VS ship {} with {} collision boxes",
            attachment.bodies.size(), mass, ship.getId(), shape.boxes().size());
        return attachment;
    }

    /** Remove every MuJoCo body of a ship together with its entities. */
    public static int clear(ServerWorld world, LoadedServerShip ship) {
        VsContactAttachment attachment = ship.getAttachment(VsContactAttachment.class);
        if (attachment == null) return 0;
        List<VsContactAttachment.Body> removed = attachment.clearBodies();
        removed.forEach(body -> ProbeDisplays.discard(world, body));
        return removed.size();
    }

    static VsContactAttachment.ShipShape captureShape(ServerWorld world, LoadedServerShip ship) {
        Vector3dc com = ship.getInertiaData().getCenterOfMass();
        Vector3dc scale = ship.getTransform().getShipToWorldScaling();
        AABBic bounds = ship.getShipAABB();
        if (bounds == null) throw new IllegalArgumentException("Selected VS ship has no collision bounds");
        List<double[]> boxes = new ArrayList<>();
        for (BlockPos pos : BlockPos.iterate(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
            for (Box box : world.getBlockState(pos).getCollisionShape(world, pos).getBoundingBoxes()) {
                boxes.add(new double[] {
                    ((box.minX + box.maxX) * 0.5 + pos.getX() - com.x()) * scale.x(),
                    ((box.minY + box.maxY) * 0.5 + pos.getY() - com.y()) * scale.y(),
                    ((box.minZ + box.maxZ) * 0.5 + pos.getZ() - com.z()) * scale.z(),
                    (box.maxX - box.minX) * 0.5 * scale.x(),
                    (box.maxY - box.minY) * 0.5 * scale.y(),
                    (box.maxZ - box.minZ) * 0.5 * scale.z()
                });
            }
        }
        if (boxes.isEmpty()) throw new IllegalArgumentException("Selected VS ship has no solid collision shapes");
        // Terrain height just outside the ship footprint (the ship itself lives in the shipyard, but the
        // machinery under it, e.g. a bearing column, is world terrain). Median of four samples.
        AABBdc world2 = ship.getWorldAABB();
        double[] heights = new double[4];
        int i = 0;
        for (double x : new double[] {world2.minX() - 2, world2.maxX() + 2}) {
            for (double z : new double[] {world2.minZ() - 2, world2.maxZ() + 2}) {
                heights[i++] = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(x), (int) Math.floor(z));
            }
        }
        Arrays.sort(heights);
        double ground = (heights[1] + heights[2]) * 0.5;
        boolean hasGround = ground > world.getBottomY();
        return new VsContactAttachment.ShipShape(boxes, new double[] {com.x(), com.y(), com.z()}, hasGround, ground);
    }

    /** Ship-owned MuJoCo body behind a display/hitbox entity, if any. Server thread. */
    public static BodyTarget bodyTarget(ServerWorld world, Entity entity) {
        ProbeEntity owner = PROBE_ENTITIES.get(entity.getUuid());
        if (owner == null) return null;
        LoadedServerShip ship = VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips().getById(owner.ship());
        VsContactAttachment attachment = ship == null ? null : ship.getAttachment(VsContactAttachment.class);
        if (attachment == null) return null;
        String uuid = entity.getUuidAsString();
        List<VsContactAttachment.Body> bodies = attachment.bodies;
        for (int index = 0; index < bodies.size(); index++) {
            if (uuid.equals(bodies.get(index).hitboxUuid) || uuid.equals(bodies.get(index).displayUuid)) {
                return new BodyTarget(attachment, index);
            }
        }
        return null;
    }

    private static void tick(ServerWorld world) {
        String dimension = VSGameUtilsKt.getDimensionId(world);
        var seen = new HashSet<VsContactAttachment>();
        var ships = VSGameUtilsKt.getShipObjectWorld(world);
        for (LoadedServerShip ship : ships.getLoadedShips()) {
            if (!dimension.equals(ship.getChunkClaimDimension())) continue;
            VsContactAttachment attachment = ship.getAttachment(VsContactAttachment.class);
            if (attachment == null || attachment.bodies.isEmpty()) continue;
            seen.add(attachment);
            attachment.activate();
            LIVE.put(attachment, new Registration(world.getRegistryKey(), ship.getId()));
            ProbeDisplays.updateAll(world, attachment);
        }
        LIVE.entrySet().removeIf(entry -> {
            Registration owner = entry.getValue();
            if (!owner.world().equals(world.getRegistryKey()) || seen.contains(entry.getKey())) return false;
            entry.getKey().close();
            if (ships.getAllShips().getById(owner.ship()) == null) {
                entry.getKey().bodies.forEach(body -> ProbeDisplays.discard(world, body));
            }
            return true;
        });
        PROBE_ENTITIES.values().removeIf(probe -> {
            if (probe.entity().getWorld() != world) return false;
            LoadedServerShip owner = ships.getLoadedShips().getById(probe.ship());
            VsContactAttachment attachment = owner == null ? null : owner.getAttachment(VsContactAttachment.class);
            String uuid = probe.entity().getUuidAsString();
            boolean obsolete = ships.getAllShips().getById(probe.ship()) == null || (owner != null && (attachment == null
                || attachment.bodies.stream().noneMatch(b -> uuid.equals(b.displayUuid) || uuid.equals(b.hitboxUuid))));
            if (obsolete) probe.entity().discard();
            return obsolete;
        });
    }
}
