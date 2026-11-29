package dev.mujocraft.collision;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import java.util.*;

public final class CollisionSync {
    private static final Map<ServerWorld, Sender> SENDERS = new IdentityHashMap<>();
    private static final class Sender {
        long generation = -1;
        byte[] definition;
        final Map<UUID, Long> sent = new HashMap<>();
    }
    private CollisionSync() {}
    public static void init() {
        PayloadTypeRegistry.playS2C().register(CollisionPayload.ID, CollisionPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(CollisionIntentPayload.ID, CollisionIntentPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(CollisionIntentPayload.ID,(payload,context) -> {
            EntityCollisions collisions = EntityCollisions.get(context.player().getWorld());
            if (collisions != null) collisions.playerIntent(context.player(),payload);
        });
    }
    public static void publish(ServerWorld world, EntityCollisions collisions, long sequence) {
        Sender sender = SENDERS.computeIfAbsent(world, ignored -> new Sender());
        if (sender.generation != collisions.generation()) {
            sender.definition = CollisionWire.definition(collisions);
            sender.generation = collisions.generation(); sender.sent.clear();
        }
        Set<UUID> connected = new HashSet<>();
        byte[] poses = null;
        for (ServerPlayerEntity player : world.getPlayers()) {
            connected.add(player.getUuid());
            if (!ServerPlayNetworking.canSend(player, CollisionPayload.ID)) continue;
            if (!Objects.equals(sender.sent.get(player.getUuid()), sender.generation)) {
                send(player, sender.generation, sequence, true, sender.definition);
                sender.sent.put(player.getUuid(), sender.generation);
            } else {
                if (poses == null) poses = CollisionWire.poses(collisions.poses());
                send(player, sender.generation, sequence, false, poses);
            }
        }
        sender.sent.keySet().retainAll(connected);
    }
    public static void unload(ServerWorld world) { SENDERS.remove(world); }
    private static void send(ServerPlayerEntity player, long generation, long sequence, boolean definition, byte[] bytes) {
        int parts = Math.max(1, (bytes.length+CollisionPayload.CHUNK-1)/CollisionPayload.CHUNK);
        for (int i = 0; i < parts; i++) {
            byte[] data = Arrays.copyOfRange(bytes, i*CollisionPayload.CHUNK, Math.min(bytes.length, (i+1)*CollisionPayload.CHUNK));
            ServerPlayNetworking.send(player, new CollisionPayload(generation, sequence, definition, i, parts, data));
        }
    }
}
