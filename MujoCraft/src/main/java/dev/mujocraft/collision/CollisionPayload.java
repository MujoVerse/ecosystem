package dev.mujocraft.collision;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record CollisionPayload(long generation, long sequence, boolean definition, int part, int parts, byte[] data) implements CustomPayload {
    public static final int CHUNK = 24*1024, MAX_PARTS = CollisionWire.MAX_BYTES/CHUNK+1;
    public static final Id<CollisionPayload> ID = new Id<>(Identifier.of("mujocraft", "entity_colliders"));
    public static final PacketCodec<RegistryByteBuf, CollisionPayload> CODEC = new PacketCodec<>() {
        @Override public CollisionPayload decode(RegistryByteBuf in) {
            var payload = new CollisionPayload(in.readLong(), in.readLong(), in.readBoolean(), in.readVarInt(), in.readVarInt(), in.readByteArray(CHUNK));
            if (payload.parts < 1 || payload.parts > MAX_PARTS || payload.part < 0 || payload.part >= payload.parts)
                throw new IllegalArgumentException("Invalid collision frame chunk");
            return payload;
        }
        @Override public void encode(RegistryByteBuf out, CollisionPayload payload) {
            out.writeLong(payload.generation); out.writeLong(payload.sequence); out.writeBoolean(payload.definition);
            out.writeVarInt(payload.part); out.writeVarInt(payload.parts); out.writeByteArray(payload.data);
        }
    };
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
