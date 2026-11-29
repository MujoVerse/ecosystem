package dev.mujobots.remote;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record RemoteStatusPayload(NbtCompound status) implements CustomPayload {
    public static final Id<RemoteStatusPayload> ID=new Id<>(Identifier.of("mujobots","remote_status"));
    public static final PacketCodec<RegistryByteBuf,RemoteStatusPayload> CODEC=new PacketCodec<>() {
        @Override public RemoteStatusPayload decode(RegistryByteBuf b){return new RemoteStatusPayload(b.readNbt());}
        @Override public void encode(RegistryByteBuf b,RemoteStatusPayload p){b.writeNbt(p.status);}
    };
    @Override public Id<? extends CustomPayload> getId(){return ID;}
}
