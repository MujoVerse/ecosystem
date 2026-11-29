package dev.minepilot.bridge;

import dev.mujobots.api.ControllableRobot;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.entity.Entity;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Transient presentation state; agent authority and labels never survive save/restart. */
public record AgentLabelPayload(int robotId,boolean driven) implements CustomPayload {
    public static final Id<AgentLabelPayload> ID=new Id<>(Identifier.of("minepilot","agent_label"));
    public static final PacketCodec<RegistryByteBuf,AgentLabelPayload> CODEC=PacketCodec.of((p,b)->{b.writeVarInt(p.robotId);b.writeBoolean(p.driven);},b->new AgentLabelPayload(b.readVarInt(),b.readBoolean()));
    @Override public Id<? extends CustomPayload> getId() {return ID;}
    static void register() {
        PayloadTypeRegistry.playS2C().register(ID,CODEC);
        EntityTrackingEvents.START_TRACKING.register((entity,player)-> {
            if(entity instanceof ControllableRobot robot&&ServerPlayNetworking.canSend(player,ID))
                ServerPlayNetworking.send(player,new AgentLabelPayload(entity.getId(),robot.controlSource() instanceof AgentDrive));
        });
    }
    static void publish(Entity entity,boolean driven) {
        for(var player:PlayerLookup.tracking(entity)) if(ServerPlayNetworking.canSend(player,ID)) ServerPlayNetworking.send(player,new AgentLabelPayload(entity.getId(),driven));
    }
}
