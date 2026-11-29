package dev.minepilot.client;

import dev.minepilot.bridge.AgentLabelPayload;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import java.util.HashSet;
import java.util.Set;

public final class AgentLabels {
    private static final Set<Integer> DRIVEN=new HashSet<>();
    private AgentLabels() {}
    public static void install() {
        ClientPlayNetworking.registerGlobalReceiver(AgentLabelPayload.ID,(packet,context)-> {
            if(packet.driven()) DRIVEN.add(packet.robotId());else DRIVEN.remove(packet.robotId());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler,client)->DRIVEN.clear());
        ClientEntityEvents.ENTITY_UNLOAD.register((entity,world)->DRIVEN.remove(entity.getId()));
    }
    public static boolean driven(int entityId) {return DRIVEN.contains(entityId);}
}
