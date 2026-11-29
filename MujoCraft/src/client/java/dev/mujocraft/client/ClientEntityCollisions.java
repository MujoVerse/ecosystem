package dev.mujocraft.client;

import dev.mujocraft.MujoCraft;
import dev.mujocraft.collision.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents;
import net.minecraft.client.MinecraftClient;
import java.io.ByteArrayOutputStream;

final class ClientEntityCollisions {
    private static EntityCollisions collisions;
    private static long sequence = -1;
    private static Assembly assembly;
    private static int lastIntentAge = -1;
    private static final class Assembly {
        final long generation, sequence;
        final boolean definition;
        final int parts;
        int next;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Assembly(CollisionPayload payload) {
            generation = payload.generation(); sequence = payload.sequence(); definition = payload.definition(); parts = payload.parts();
        }
    }
    static void init() {
        EntityCollisions.intentSender((entity,payload) -> {
            var player = MinecraftClient.getInstance().player;
            if (entity != player || player.age == lastIntentAge || !ClientPlayNetworking.canSend(CollisionIntentPayload.ID)) return;
            lastIntentAge = player.age;
            ClientPlayNetworking.send(payload);
        });
        ClientPlayNetworking.registerGlobalReceiver(CollisionPayload.ID, (payload, context) -> context.client().execute(() -> receive(context.client(), payload)));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> clear());
        ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register((client, world) -> clear());
    }
    private static void clear() {
        var player = MinecraftClient.getInstance().player;
        if (player != null) EntityCollisions.contact(player).clear();
        if (collisions != null) collisions.close();
        collisions = null; assembly = null; sequence = -1; lastIntentAge = -1;
    }
    private static void receive(MinecraftClient client, CollisionPayload payload) {
        if (client.world == null || payload.sequence() < sequence) return;
        try {
            if (payload.part() == 0) assembly = new Assembly(payload);
            Assembly frame = assembly;
            if (frame == null || frame.generation != payload.generation() || frame.sequence != payload.sequence()
                || frame.definition != payload.definition() || frame.parts != payload.parts() || frame.next != payload.part()) {
                throw new IllegalArgumentException("Out-of-order collision frame");
            }
            frame.bytes.writeBytes(payload.data()); frame.next++;
            if (frame.bytes.size() > CollisionWire.MAX_BYTES) throw new IllegalArgumentException("Collision frame exceeds size limit");
            if (frame.next != frame.parts) return;
            assembly = null;
            if (payload.definition()) {
                CollisionWire.Definition definition = CollisionWire.definition(frame.bytes.toByteArray());
                if (collisions == null) collisions = new EntityCollisions(client.world, null);
                collisions.clientDefinition(payload.generation(), definition.geometry(), definition.anchor(), definition.poses(),client.player);
            } else if (collisions != null && collisions.generation() == payload.generation()) {
                collisions.clientPoses(CollisionWire.poses(frame.bytes.toByteArray()), client.player);
            }
            sequence = payload.sequence();
        } catch (IllegalArgumentException error) {
            clear(); MujoCraft.LOGGER.warn("Rejected collision snapshot", error);
        }
    }
}
