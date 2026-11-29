package dev.mujobots.drone;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class DroneControl {
    public static final EntityType<DroneEntity> TYPE = Registry.register(Registries.ENTITY_TYPE,
        Identifier.of("mujobots", "drone"), EntityType.Builder.create(DroneEntity::new, SpawnGroup.MISC)
            .dimensions(.72f, .24f).maxTrackingRange(8).trackingTickInterval(1).disableSummon().build());
    public static final Item KIT = Registry.register(Registries.ITEM, Identifier.of("mujobots", "drone_kit"),
        new Item(new Item.Settings().maxCount(1)) {
            @Override public ActionResult useOnBlock(ItemUsageContext context) {
                if (context.getSide() != Direction.UP || context.getPlayer() == null) return ActionResult.PASS;
                var center = context.getBlockPos().toCenterPos();
                var surface = new Vec3d(center.x, context.getHitPos().y, center.z);
                if (context.getWorld() instanceof ServerWorld world) {
                    if (DroneEntity.deploy(world, surface, context.getPlayerYaw()) == null) return ActionResult.FAIL;
                    if (!context.getPlayer().isCreative()) context.getStack().decrement(1);
                }
                return ActionResult.success(context.getWorld().isClient);
            }
        });

    private static final double LINK_RANGE = 48;
    private static final int INPUT_TIMEOUT_TICKS = 20;
    private static final Map<ServerPlayerEntity, Lease> LEASES = new HashMap<>();
    private static long nextToken;

    private DroneControl() {}

    static final class Lease {
        final ServerPlayerEntity player;
        final DroneEntity drone;
        final long token = ++nextToken;
        long lastInput;
        long lastAcroAction = Long.MIN_VALUE;

        Lease(ServerPlayerEntity player, DroneEntity drone) {
            this.player = player;
            this.drone = drone;
            this.lastInput = drone.getWorld().getTime();
        }
    }

    public static void install() {
        DroneModel.configure(FabricLoader.getInstance().getConfigDir().resolve("mujobots/drone.json"));
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> entries.add(KIT));
        DronePackets.register();
        ServerPlayNetworking.registerGlobalReceiver(DronePackets.Input.ID, (packet, context) -> receive(context.player(), packet));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> release(LEASES.get(handler.player), false));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (Lease lease : List.copyOf(LEASES.values())) {
                if (lease.player.getServer() == server) release(lease, false);
            }
            for (ServerWorld world : server.getWorlds())
                for (DroneEntity drone : world.getEntitiesByType(TYPE, entity -> true)) drone.finishTrace();
        });
    }

    public static boolean connect(ServerPlayerEntity player, DroneEntity drone) {
        Lease current = LEASES.get(player);
        if ((current != null && current.drone != drone) || player.hasVehicle()
            || dev.mujobots.remote.RobotRemote.isControlling(player)) return feedback(player, "operator_busy");
        if (!usable(player, drone) || player.squaredDistanceTo(drone) > 36 || !player.canSee(drone))
            return feedback(player, "unavailable");
        if (!ServerPlayNetworking.canSend(player, DronePackets.Link.ID)) return feedback(player, "pilot_required");
        if (current != null) return true;
        if (drone.pilot != null || drone.mode() != Quadrotor.Mode.OFF) return feedback(player, "busy");
        var lease = new Lease(player, drone);
        LEASES.put(player, lease);
        drone.pilot = lease;
        ServerPlayNetworking.send(player, new DronePackets.Link(drone.getId(), lease.token));
        return true;
    }

    /** Server-thread queries for player-facing controllers sharing this operator. */
    public static boolean isPiloting(ServerPlayerEntity player) { return LEASES.containsKey(player); }

    public static boolean leave(ServerPlayerEntity player) {
        Lease lease = LEASES.get(player);
        if (lease == null) return false;
        release(lease, true);
        return true;
    }

    private static boolean feedback(ServerPlayerEntity player, String key) {
        player.sendMessage(Text.translatable("drone.mujobots." + key), true);
        return false;
    }

    private static boolean usable(ServerPlayerEntity player, DroneEntity drone) {
        return !drone.isRemoved() && player.isAlive() && !player.isDisconnected() && !player.isSpectator() && !player.hasVehicle()
            && !player.isFallFlying() && player.getWorld() == drone.getWorld();
    }

    private static boolean inRange(Lease lease) {
        return usable(lease.player, lease.drone) && lease.player.squaredDistanceTo(lease.drone) <= LINK_RANGE * LINK_RANGE;
    }

    private static void receive(ServerPlayerEntity player, DronePackets.Input input) {
        Lease lease = LEASES.get(player);
        if (lease == null || input.token() != lease.token || !input.valid()) return;
        if (input.action() == DronePackets.Input.RELEASE || !inRange(lease)) {
            release(lease, true);
            return;
        }
        long now = lease.drone.getWorld().getTime();
        lease.lastInput = now;
        Quadrotor flight = lease.drone.flight();
        switch (input.action()) {
            case DronePackets.Input.FLY -> flight.pilot(input.stick());
            case DronePackets.Input.LAND -> flight.land();
            case DronePackets.Input.ACRO -> {
                if (lease.lastAcroAction != now) {
                    lease.lastAcroAction = now;
                    flight.toggleAcro();
                }
            }
            case DronePackets.Input.HOLD -> {
                if (flight.mode() == Quadrotor.Mode.ACRO) flight.toggleAcro();
                flight.pilot(Quadrotor.Stick.ZERO);
            }
        }
    }

    static void tick(DroneEntity drone) {
        Lease lease = drone.pilot;
        if (lease != null && (!inRange(lease) || drone.getWorld().getTime() - lease.lastInput >= INPUT_TIMEOUT_TICKS))
            release(lease, true);
    }

    public static void unload(DroneEntity drone) {
        release(drone.pilot, true);
        drone.finishTrace();
    }

    private static void release(Lease lease, boolean notify) {
        if (lease == null || !LEASES.remove(lease.player, lease)) return;
        lease.drone.pilot = null;
        lease.drone.flight().land();
        if (notify && !lease.player.isDisconnected() && ServerPlayNetworking.canSend(lease.player, DronePackets.Link.ID))
            ServerPlayNetworking.send(lease.player, new DronePackets.Link(-1, lease.token));
    }

}
