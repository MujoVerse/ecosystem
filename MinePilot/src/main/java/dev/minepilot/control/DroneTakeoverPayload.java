package dev.minepilot.control;

import dev.mujobots.drone.DroneControl;
import dev.mujobots.drone.DroneEntity;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** The explicit take-over action; MujoBots validates and owns the resulting flight lease. */
public record DroneTakeoverPayload(int entityId) implements CustomPayload {
    public static final Id<DroneTakeoverPayload> ID = new Id<>(Identifier.of("minepilot", "drone_takeover"));
    public static final PacketCodec<RegistryByteBuf, DroneTakeoverPayload> CODEC =
        CustomPayload.codecOf((packet, buf) -> buf.writeVarInt(packet.entityId), buf -> new DroneTakeoverPayload(buf.readVarInt()));

    public static void register() {
        PayloadTypeRegistry.playC2S().register(ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ID, (packet, context) -> {
            if (context.player().getServerWorld().getEntityById(packet.entityId) instanceof DroneEntity drone)
                DroneControl.connect(context.player(), drone);
        });
    }

    @Override public Id<DroneTakeoverPayload> getId() { return ID; }
}
