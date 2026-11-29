package dev.minearena;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record MatchUiActionPayload(int request,String action,String robot,int value,int side,int other) implements CustomPayload {
    public static final Id<MatchUiActionPayload> ID=new Id<>(Identifier.of("minearena","ui_action"));
    public static final PacketCodec<RegistryByteBuf,MatchUiActionPayload> CODEC=new PacketCodec<>() {
        @Override public MatchUiActionPayload decode(RegistryByteBuf b){
            return new MatchUiActionPayload(b.readVarInt(),b.readString(24),b.readString(128),b.readVarInt(),b.readVarInt(),b.readVarInt());
        }
        @Override public void encode(RegistryByteBuf b,MatchUiActionPayload p){
            b.writeVarInt(p.request);b.writeString(p.action,24);b.writeString(p.robot,128);b.writeVarInt(p.value);b.writeVarInt(p.side);b.writeVarInt(p.other);
        }
    };
    @Override public Id<? extends CustomPayload> getId(){return ID;}
}
